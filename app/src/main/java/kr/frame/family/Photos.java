package kr.frame.family;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import org.json.*;
import java.io.*;
import java.security.MessageDigest;
import java.util.*;

final class Photos {
    private final File dir;
    private boolean retired;
    private long cacheVersion;
    private static final int COUNT = 48;
    private static final long BYTES = 32L * 1024 * 1024;
    Photos(File dir) {this.dir=dir;}
    static String hash(String s) {
        try {
            byte[] bytes=MessageDigest.getInstance("SHA-256").digest(s.getBytes("UTF-8"));
            final char[] hex="0123456789abcdef".toCharArray(); StringBuilder b=new StringBuilder(64);
            for (byte v:bytes) {b.append(hex[(v>>4)&15]);b.append(hex[v&15]);}
            return b.toString();
        } catch(Exception ex){throw new IllegalStateException(ex);}
    }
    private String name(String id,String key) {return id+"-"+hash(key).substring(0,16)+".jpg";}
    File[] files() {File[] fs=dir.listFiles();return fs==null?new File[0]:fs;}
    private static boolean saved(String n){return n.matches("[0-9]+-[a-f0-9]{16}\\.jpg");}
    synchronized JSONArray cached() throws JSONException {
        JSONArray a=new JSONArray(); Set<String> ids=new HashSet<String>();
        File[] fs=files(); Arrays.sort(fs,new Comparator<File>(){public int compare(File a,File b){return Long.compare(b.lastModified(),a.lastModified());}});
        for(File f:fs){
            String n=f.getName();
            if(!saved(n)) continue;
            String id=n.substring(0,n.indexOf('-'));
            if(ids.add(id)) a.put(new JSONArray().put(id).put("").put("cache").put(n));
        }
        return a;
    }
    synchronized void retain(JSONArray rows) throws JSONException {
        cacheVersion++;
        Map<String,File> stale=new HashMap<String,File>();
        Set<String> storedIds=new HashSet<String>();
        for(File file:files()) {
            String fileName=file.getName();
            if(saved(fileName)) {
                stale.put(fileName,file);
                storedIds.add(fileName.substring(0,fileName.indexOf('-')));
            }
        }
        for(int i=0;i<rows.length() && !storedIds.isEmpty();i++) {
            JSONArray row=rows.getJSONArray(i);
            String id=row.getString(0);
            if(storedIds.remove(id)) stale.remove(name(id,row.getString(1)));
        }
        for(File old:stale.values()) old.delete();
    }
    synchronized void freeze() { retired=true; cacheVersion++; }
    synchronized void retire() { freeze(); for(File f:files()) f.delete(); dir.delete(); }
    synchronized long version() { return cacheVersion; }

    synchronized byte[] get(String n) throws IOException {
        if (!saved(n)) return null;
        File f=new File(dir,n); if(!f.isFile()) return null;
        byte[] b=Album.read(new FileInputStream(f),4*1024*1024);
        f.setLastModified(System.currentTimeMillis()); return b;
    }
    synchronized void put(String n,byte[] bytes,long startedAt) throws IOException {
        if (retired || startedAt!=cacheVersion || (!dir.isDirectory() && !dir.mkdirs())) return;
        File temp=File.createTempFile("downloading-",".tmp",dir);
        try {
            try(FileOutputStream s=new FileOutputStream(temp)){s.write(bytes);}
            if(!temp.renameTo(new File(dir,n))) return;
        } finally {temp.delete();}
        File[] fs=files(); Arrays.sort(fs,new Comparator<File>(){public int compare(File a,File b){return Long.compare(b.lastModified(),a.lastModified());}});
        long total=0;int count=0;
        for(File f:fs) if(saved(f.getName())){
            total+=f.length();count++;if(count>COUNT||total>BYTES) f.delete();
        }
    }
    byte[] image(Album album, JSONArray row) throws Exception {
        String id=row.getString(0), key=row.getString(1), size=row.getString(2);
        if (!id.matches("[0-9]+")) throw new Album.Problem("image","사진 번호를 확인할 수 없습니다.");
        if ("cache".equals(size)){
            String file=row.optString(3); byte[] b=file.startsWith(id+"-")?get(file):null;
            if(b==null) throw new Album.Problem("image","저장된 사진이 정리되었습니다.");
            return b;
        }
        if (!size.equals("xl") && !size.equals("m") && !size.equals("sm")) throw new Album.Problem("image","사진 크기를 확인할 수 없습니다.");
        long startedAt=version();
        String target=name(id,key); byte[] saved=get(target); if(saved!=null) return saved;
        byte[] raw;
        try{raw=album.thumbnail(id,key,size);}catch(Album.Problem ex){
            if(ex.kind.equals("access")) {album.login(); raw=album.thumbnail(id,key,size);}
            else if ((ex.kind.equals("missing")||ex.kind.equals("image")) && size.equals("xl")) raw=album.thumbnail(id,key,"m");
            else throw ex;
        }
        byte[] result=fit(raw);
        try {put(target,result,startedAt);} catch(IOException ignore) { /* Playback still works when storage is full. */ }
        return result;
    }
    static byte[] fit(byte[] src) throws IOException {
        BitmapFactory.Options opts=new BitmapFactory.Options(); opts.inJustDecodeBounds=true;
        BitmapFactory.decodeByteArray(src,0,src.length,opts); int longest=Math.max(opts.outWidth,opts.outHeight);
        if(longest<1) throw new Album.Problem("image","표시할 수 있는 미리보기가 없습니다.");
        opts.inJustDecodeBounds=false;opts.inSampleSize=1;
        while(longest/(2*opts.inSampleSize)>=1280) opts.inSampleSize*=2;
        Bitmap img=BitmapFactory.decodeByteArray(src,0,src.length,opts);
        if(img==null) throw new Album.Problem("image","사진을 열 수 없습니다.");
        try {
            int w=img.getWidth(), h=img.getHeight(); int max=Math.max(w,h);
            if(max>1280) {
                Bitmap scaled=Bitmap.createScaledBitmap(img,Math.max(1,(int)Math.round(w*1280.0/max)),Math.max(1,(int)Math.round(h*1280.0/max)),true);
                if(scaled!=img){img.recycle();img=scaled;}
            }
            ByteArrayOutputStream result=new ByteArrayOutputStream();
            if (!img.compress(Bitmap.CompressFormat.JPEG,87,result)) throw new Album.Problem("image","사진을 준비하지 못했습니다.");
            return result.toByteArray();
        } finally {img.recycle();}
    }
}
