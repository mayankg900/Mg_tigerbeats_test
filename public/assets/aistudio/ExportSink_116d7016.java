package com.mg.tigerbeats.studio;

import android.content.*;
import android.net.Uri;
import android.os.*;
import android.provider.MediaStore;
import android.util.Base64;
import java.io.*;
import java.util.UUID;

/** Owns just one incomplete export. Never open an existing public file for overwrite. */
final class ExportSink {
    private final Context context;
    private OutputStream out;
    private File file;
    private Uri uri;
    private long remaining;
    private String token;
    ExportSink(Context context) { this.context=context; }
    synchronized String begin(String name,String mime,long bytes) {
        if(out!=null || name==null || !name.matches("[A-Za-z0-9_. -]{1,180}") || name.startsWith(".") ||
            bytes<=0 || bytes>0xffffffffL || mime==null || mime.length()>100) return "";
        try {
            if(Build.VERSION.SDK_INT>=29){
                ContentValues v=new ContentValues();
                v.put(MediaStore.MediaColumns.DISPLAY_NAME,name);
                v.put(MediaStore.MediaColumns.MIME_TYPE,mime);
                v.put(MediaStore.MediaColumns.RELATIVE_PATH,"Download/TigerBeatsStudio");
                v.put(MediaStore.MediaColumns.IS_PENDING,1);
                uri=context.getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI,v);
                if(uri==null) throw new IOException();
                out=context.getContentResolver().openOutputStream(uri);
            }else{
                File dir=new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),"TigerBeatsStudio");
                if(!dir.isDirectory() && !dir.mkdirs()) throw new IOException();
                File dest=new File(dir,name);
                if(!dest.createNewFile()) throw new IOException();
                file=dest; out=new FileOutputStream(file);
            }
            if(out==null) throw new IOException();
            remaining=bytes;return token=UUID.randomUUID().toString();
        }catch(Exception failure){discard();return "";}
    }
    synchronized boolean append(String id,String data){
        if(token==null || !token.equals(id))return false;
        try{
            if(data==null || data.length()>262144)throw new IOException();
            byte[] block=Base64.decode(data,Base64.NO_WRAP);
            if(block.length>remaining)throw new IOException();
            out.write(block);remaining-=block.length;return true;
        }catch(Exception failure){discard();return false;}
    }
    synchronized boolean finish(String id,boolean commit){
        if(token==null || !token.equals(id))return false;
        try{
            if(!commit || remaining!=0)throw new IOException();
            out.close();out=null;
            if(uri!=null){
                ContentValues v=new ContentValues();v.put(MediaStore.MediaColumns.IS_PENDING,0);
                if(context.getContentResolver().update(uri,v,null,null)!=1)throw new IOException();
            }
            uri=null;file=null;token=null;return true;
        }catch(Exception failure){discard();return false;}
    }
    synchronized void discard(){
        try{if(out!=null)out.close();}catch(IOException ignored){}
        try{if(uri!=null)context.getContentResolver().delete(uri,null,null);}catch(RuntimeException ignored){}
        if(file!=null)file.delete();
        uri=null;file=null;token=null;out=null;
    }
}
