package com.yisheng.sub;

import android.content.Context;
import android.content.res.AssetManager;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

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

    private static void deleteRecursive(File f) {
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
