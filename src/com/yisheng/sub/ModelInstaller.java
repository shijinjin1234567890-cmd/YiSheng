package com.yisheng.sub;

import android.content.Context;
import android.content.res.AssetManager;
import android.util.Log;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * 把打包在 assets 里的识别模型搬到应用私有目录。
 * Vosk 的 Model 只认真实文件路径，不能直接读 assets。
 */
public final class ModelInstaller {

    private static final String TAG = "ModelInstaller";

    private ModelInstaller() {
    }

    public interface Progress {
        void onStep(String message);
    }

    public static File ensure(Context context, String assetDir, String name) throws IOException {
        return ensure(context, assetDir, name, null);
    }

    public static File ensure(Context context, String assetDir, String name, Progress progress)
            throws IOException {
        File target = new File(context.getFilesDir(), name);
        File stamp = new File(target, ".installed");
        if (stamp.exists()) {
            return target;
        }
        if (target.exists()) {
            deleteRecursive(target);
        }
        if (!target.mkdirs()) {
            throw new IOException("无法创建模型目录: " + target);
        }
        copyDir(context.getAssets(), assetDir, target, progress);
        // 空文件当标记，下次直接跳过
        if (!stamp.createNewFile()) {
            Log.w(TAG, "标记文件写入失败，下次仍会重新复制");
        }
        return target;
    }

    private static void copyDir(AssetManager am, String assetPath, File destDir,
                                Progress progress) throws IOException {
        String[] children = am.list(assetPath);
        if (children == null || children.length == 0) {
            copyFile(am, assetPath, new File(destDir, new File(assetPath).getName()));
            return;
        }
        for (String child : children) {
            String childAsset = assetPath + "/" + child;
            File childDest = new File(destDir, child);
            String[] grand = am.list(childAsset);
            if (grand != null && grand.length > 0) {
                if (!childDest.mkdirs() && !childDest.isDirectory()) {
                    throw new IOException("无法创建目录: " + childDest);
                }
                copyDir(am, childAsset, childDest, progress);
            } else {
                if (progress != null) {
                    progress.onStep("正在准备模型 " + child);
                }
                copyFile(am, childAsset, childDest);
            }
        }
    }

    private static void copyFile(AssetManager am, String assetPath, File dest) throws IOException {
        InputStream in = null;
        OutputStream out = null;
        try {
            in = am.open(assetPath);
            out = new FileOutputStream(dest);
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
            out.flush();
        } finally {
            if (in != null) {
                try {
                    in.close();
                } catch (IOException ignored) {
                }
            }
            if (out != null) {
                try {
                    out.close();
                } catch (IOException ignored) {
                }
            }
        }
    }

    /** 解压总量上限：异常/被替换的包最多写到 1.5GB 就中止，防撑爆磁盘 */
    private static final long MAX_UNZIP_BYTES = 1610612736L;
    /** 条目数上限：正常模型几百个条目，过多说明包不对 */
    private static final int MAX_UNZIP_ENTRIES = 20000;
    /** 解压过程中至少要保持的剩余空间 */
    private static final long MIN_REMAINING_BYTES = 64L * 1024 * 1024;
    /** 下载体上限：官方模型 zip 约 127MB，异常大的响应（错误或劫持）直接中止 */
    private static final long MAX_DOWNLOAD_BYTES = 268435456L;

    /**
     * 联网下载 zip 模型包并解压到应用私有目录（首次一次性，之后靠 .installed 标记跳过）。
     * 任何失败都抛 IOException，调用方负责回退（通常是 assets 内置模型）。
     *
     * @param minFreeBytes 下载+解压过程中需要的最低可用空间（含 zip 本体和解压结果）
     * @return 真正含模型文件的目录（zip 里可能多套一层目录，会自动剥掉）
     */
    public static File ensureDownloaded(Context context, String name, String url,
                                        long minFreeBytes, Progress progress) throws IOException {
        File root = new File(context.getFilesDir(), name);
        File stamp = new File(root, ".installed");
        if (stamp.exists()) {
            return locateModelRoot(root);
        }
        File filesDir = context.getFilesDir();
        if (filesDir.getUsableSpace() < minFreeBytes) {
            throw new IOException("存储空间不足（需要约 "
                    + (minFreeBytes >> 20) + " MB 可用）");
        }
        // 没有标记但里面已有完整模型（上次标记写入失败/被误删）：补标记复用，别删了重下。
        // 结构不完整（上次解压中断）时 locateModelRoot 会抛错，走删除重下。
        if (root.isDirectory() && root.list() != null && root.list().length > 0) {
            try {
                File modelRoot = locateModelRoot(root);
                if (stamp.createNewFile()) {
                    return modelRoot;
                }
                Log.w(TAG, "标记补写失败，删了重下: " + root);
            } catch (IOException e) {
                Log.w(TAG, "残留目录结构不完整，删了重下: " + root);
            }
            deleteRecursive(root);
        } else if (root.exists()) {
            deleteRecursive(root);
        }
        File zip = new File(filesDir, name + ".zip.part");
        if (zip.exists() && !zip.delete()) {
            // 旧分片删不掉就别覆盖写：可能混进旧内容，直接失败走回退
            throw new IOException("旧的下载分片删不掉: " + zip);
        }
        try {
            download(zip, url, progress);
            if (!root.mkdirs()) {
                throw new IOException("无法创建模型目录: " + root);
            }
            unzip(zip, root);
        } catch (IOException e) {
            deleteRecursive(root);
            throw e;
        } finally {
            if (zip.exists() && !zip.delete()) {
                Log.w(TAG, "下载分片清理失败: " + zip);
            }
        }
        // 先验证目录结构再写标记：结构不对时抛错且不留标记，下次启动自动重下
        File modelRoot = locateModelRoot(root);
        if (!stamp.createNewFile()) {
            deleteRecursive(root);
            throw new IOException("安装标记写入失败: " + stamp);
        }
        return modelRoot;
    }

    /**
     * vosk 官方 zip 习惯把模型套在顶层目录里（vosk-model-xxx/am/...），
     * 剥掉这一层，让返回值直接就是含 am/graph 的模型根。
     */
    private static File locateModelRoot(File root) throws IOException {
        if (new File(root, "am").isDirectory() || new File(root, "final.mdl").isFile()) {
            return root;
        }
        File[] children = root.listFiles();
        if (children != null) {
            for (File child : children) {
                if (child.isDirectory() && (new File(child, "am").isDirectory()
                        || new File(child, "final.mdl").isFile())) {
                    return child;
                }
            }
        }
        throw new IOException("解压结果里找不到模型文件: " + root);
    }

    private static void download(File dest, String url, Progress progress) throws IOException {
        HttpURLConnection connection = null;
        InputStream in = null;
        OutputStream out = null;
        try {
            connection = (HttpURLConnection) URI.create(url).toURL().openConnection();
            connection.setConnectTimeout(15000);
            connection.setReadTimeout(30000);
            connection.setUseCaches(false);
            int status = connection.getResponseCode();
            if (status < 200 || status >= 300) {
                throw new IOException("下载失败 HTTP " + status);
            }
            long total = connection.getContentLength();
            if (total > MAX_DOWNLOAD_BYTES) {
                throw new IOException("下载体异常大（" + (total >> 20) + " MB），已中止");
            }
            in = connection.getInputStream();
            out = new FileOutputStream(dest);
            byte[] buf = new byte[64 * 1024];
            long got = 0;
            int lastPct = -1;
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                got += n;
                if (got > MAX_DOWNLOAD_BYTES) {
                    throw new IOException("下载体超过上限（" + (MAX_DOWNLOAD_BYTES >> 20)
                            + " MB），已中止");
                }
                if (progress != null && total > 0) {
                    int pct = (int) (got * 100 / total);
                    if (pct != lastPct) {
                        lastPct = pct;
                        progress.onStep("正在下载高清识别模型 " + pct + "%（"
                                + (got >> 20) + "/" + (total >> 20) + " MB，仅一次）");
                    }
                }
            }
            out.flush();
            if (total > 0 && got != total) {
                throw new IOException("下载不完整: " + got + "/" + total + " 字节");
            }
        } finally {
            if (in != null) {
                try {
                    in.close();
                } catch (IOException ignored) {
                }
            }
            if (out != null) {
                try {
                    out.close();
                } catch (IOException e) {
                    // 磁盘写满等错误可能到 close 才报告，吞了会继续写 .installed 标记
                    throw e;
                }
            }
            // 响应体读完了，不用 disconnect，底层连接可以复用
        }
    }

    /** 流式解压，带路径穿越防护（条目不允许逃出目标目录）+ 总量/剩余空间双保险。 */
    private static void unzip(File zip, File destDir) throws IOException {
        ZipInputStream zin = null;
        try {
            zin = new ZipInputStream(new FileInputStream(zip));
            String destPath = destDir.getCanonicalPath();
            byte[] buf = new byte[64 * 1024];
            long totalBytes = 0;
            int entries = 0;
            long sinceSpaceCheck = 0;
            ZipEntry entry;
            while ((entry = zin.getNextEntry()) != null) {
                if (++entries > MAX_UNZIP_ENTRIES) {
                    throw new IOException("压缩包条目过多（" + entries + "），已中止");
                }
                File out = new File(destDir, entry.getName());
                String outPath = out.getCanonicalPath();
                if (!outPath.equals(destPath)
                        && !outPath.startsWith(destPath + File.separator)) {
                    throw new IOException("压缩包包含非法路径: " + entry.getName());
                }
                if (entry.isDirectory()) {
                    if (!out.mkdirs() && !out.isDirectory()) {
                        throw new IOException("无法创建目录: " + out);
                    }
                } else {
                    File parent = out.getParentFile();
                    if (parent != null && !parent.exists() && !parent.mkdirs()) {
                        throw new IOException("无法创建目录: " + parent);
                    }
                    FileOutputStream fos = null;
                    try {
                        fos = new FileOutputStream(out);
                        int n;
                        while ((n = zin.read(buf)) > 0) {
                            fos.write(buf, 0, n);
                            totalBytes += n;
                            sinceSpaceCheck += n;
                            if (totalBytes > MAX_UNZIP_BYTES) {
                                throw new IOException("解压总量超限（"
                                        + (totalBytes >> 20) + " MB），已中止");
                            }
                            // 每写约 8MB 看一眼剩余空间，中途写满也能及时收手
                            if (sinceSpaceCheck >= 8L * 1024 * 1024) {
                                sinceSpaceCheck = 0;
                                long usable = destDir.getUsableSpace();
                                if (usable >= 0 && usable < MIN_REMAINING_BYTES) {
                                    throw new IOException("存储空间不足（剩余 "
                                            + (usable >> 20) + " MB），已中止解压");
                                }
                            }
                        }
                    } finally {
                        if (fos != null) {
                            try {
                                fos.close();
                            } catch (IOException e) {
                                // close 时才报告的写错误（典型：磁盘写满）不能吞
                                throw e;
                            }
                        }
                    }
                }
                zin.closeEntry();
            }
        } finally {
            if (zin != null) {
                try {
                    zin.close();
                } catch (IOException ignored) {
                }
            }
        }
    }

    public static void deleteRecursive(File f) {
        if (f.isDirectory()) {
            File[] children = f.listFiles();
            if (children != null) {
                for (File c : children) {
                    deleteRecursive(c);
                }
            }
        }
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }
}
