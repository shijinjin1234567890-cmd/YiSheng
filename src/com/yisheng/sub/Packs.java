package com.yisheng.sub;

import android.content.Context;
import android.content.SharedPreferences;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;

final class Packs {
    static final class Part {
        final String group, name, hash, url;
        final long size;
        Part(String line) {
            String[] v=line.split("\\|", -1);
            group=v[0]; name=v[1]; size=Long.parseLong(v[2]); hash=v[3]; url=v[4];
        }
    }
    interface Progress { void show(String text); }
    static String recognition(String lang) {
        switch(lang) {
            case "ja": return "asr-ja-v1";
            case "ko": return "asr-ko-v1";
            case "en": return "sherpa-model";
            default: throw new IllegalArgumentException(lang);
        }
    }
    static String translation(String lang) { return lang.equals("en") ? "mt" : "m2m100-v1"; }
    static boolean needsOffline(SharedPreferences prefs) {
        return prefs.getBoolean("offline_only",false) || prefs.getString("baidu_appid","").trim().isEmpty()
                || prefs.getString("baidu_secret","").trim().isEmpty();
    }
    final Context context;
    final List<Part> files=new ArrayList<>();
    Packs(Context ctx) throws IOException {
        context=ctx.getApplicationContext();
        try(BufferedReader r=new BufferedReader(new InputStreamReader(context.getAssets().open("models.tsv"),StandardCharsets.UTF_8))) {
            String line;
            while((line=r.readLine())!=null) files.add(new Part(line));
        }
    }
    File dir(String group) { return new File(context.getFilesDir(),group); }
    List<Part> plan(String lang, boolean offline) {
        List<Part> list=new ArrayList<>();
        for(Part p:files) if(p.group.equals(recognition(lang)) || offline && p.group.equals(translation(lang))) list.add(p);
        return list;
    }
    boolean present(Part p) { return new File(dir(p.group),p.name).length()==p.size; }
    boolean ready(String group) {
        boolean found=false;
        for(Part p:files) if(p.group.equals(group)) { found=true; if(!present(p)) return false; }
        return found;
    }
    long missing(String lang, boolean offline) {
        long bytes=0;
        for(Part p:plan(lang,offline)) if(!present(p)) {
            long partial = new File(dir(p.group),p.name+".part").length();
            bytes+=p.size - (partial < p.size ? partial : 0);
        }
        return bytes;
    }
    void prepare(String lang,boolean offline,Progress progress) throws Exception {
        synchronized(Packs.class) {
            long needed=missing(lang,offline);
            if(needed>0 && context.getFilesDir().getUsableSpace()<needed+16000000L) throw new IOException("存储空间不足");
            for(Part p:plan(lang,offline)) {
                cancelled();
                File folder=dir(p.group);
                if(!folder.isDirectory() && !folder.mkdirs()) throw new IOException("无法创建模型目录");
                File dest=new File(folder,p.name);
                if(!present(p)) fetch(p,dest,progress);
            }
            if(!lang.equals("en") && ready(translation(lang))) {
                for(String name:new String[]{"pieces.txt","merges.txt"}) {
                    File dest=new File(dir(translation(lang)),name);
                    if(dest.isFile() && dest.length()>0) continue;
                    File tmp=new File(dest.getPath()+".tmp");
                    try(InputStream in=context.getAssets().open(name)) {
                        Files.copy(in,tmp.toPath(),StandardCopyOption.REPLACE_EXISTING);
                    }
                    promote(tmp,dest);
                }
            }
        }
    }
    private static void cancelled() throws InterruptedIOException {
        if(Thread.currentThread().isInterrupted()) throw new InterruptedIOException("下载已暂停");
    }
    private static void promote(File tmp,File dest) throws IOException {
        Files.move(tmp.toPath(),dest.toPath(),StandardCopyOption.REPLACE_EXISTING,StandardCopyOption.ATOMIC_MOVE);
    }
    private void fetch(Part p,File dest,Progress progress) throws Exception {
        File tmp=new File(dest.getPath()+".part");
        long start=tmp.length();
        if(start>p.size) { Files.delete(tmp.toPath()); start=0; }
        byte[] buf=new byte[131072];
        if(start<p.size) {
            HttpURLConnection c=(HttpURLConnection)new URL(p.url).openConnection();
            try {
                c.setConnectTimeout(20000); c.setReadTimeout(30000);
                c.setRequestProperty("Accept-Encoding","identity");
                if(start>0) c.setRequestProperty("Range","bytes="+start+"-");
                int status=c.getResponseCode();
                if(status==200) start=0;
                else if(status!=206 || !("bytes "+start+"-"+(p.size-1)+"/"+p.size).equals(c.getHeaderField("Content-Range")))
                    throw new IOException("下载源返回 "+status+"，请重试");
                try(InputStream in=c.getInputStream(); OutputStream out=new FileOutputStream(tmp,start>0)) {
                    long total=start, last=0;
                    int n;
                    while((n=in.read(buf))!=-1) {
                        cancelled();
                        if(total+n>p.size) throw new IOException("文件大小异常");
                        out.write(buf,0,n); total+=n;
                        long now=System.currentTimeMillis();
                        if(now-last>350) { progress.show(p.name+"  "+(total*100/p.size)+"%"); last=now; }
                    }
                }
            } finally { c.disconnect(); }
        }
        if(tmp.length()!=p.size) throw new IOException("下载中断，可继续下载");
        progress.show("正在校验 "+p.name);
        MessageDigest md=MessageDigest.getInstance("SHA-256");
        try(InputStream in=new FileInputStream(tmp)) {
            int n;
            while((n=in.read(buf))!=-1) { cancelled(); md.update(buf,0,n); }
        }
        StringBuilder digest=new StringBuilder();
        for(byte v:md.digest()) digest.append(String.format(Locale.ROOT,"%02x",v & 255));
        if(!digest.toString().equals(p.hash)) { Files.delete(tmp.toPath()); throw new IOException("文件校验失败，请重试"); }
        promote(tmp,dest);
    }
}
