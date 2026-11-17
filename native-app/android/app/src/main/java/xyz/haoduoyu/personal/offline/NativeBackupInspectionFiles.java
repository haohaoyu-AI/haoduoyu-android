package xyz.haoduoyu.personal.offline;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.UUID;

/** Ephemeral app-private copies only; never a database, restore file or authorization store.
 * Raw source bytes may contain old permission flags, but nothing here interprets or activates them.
 * Digest protects against accidental cache damage, not a malicious rewrite/authenticity claim.
 */
public final class NativeBackupInspectionFiles {
    public static final long TTL_MILLIS=30*60*1000L;
    private static final int MAGIC=0x48424931;
    private static final java.util.concurrent.atomic.AtomicInteger NEXT_REQUEST=new java.util.concurrent.atomic.AtomicInteger(4201);
    private NativeBackupInspectionFiles(){}
    public static String request(File directory)throws IOException{
        if(!directory.isDirectory()&&!directory.mkdirs())throw new IOException("无法创建私有只读副本目录");
        cleanupExpired(directory);String token=UUID.randomUUID().toString();int request=NEXT_REQUEST.getAndIncrement();if(request>65534)throw new IOException("本次页面文件选择次数过多，请重新启动 App");
        try(DataOutputStream out=new DataOutputStream(new FileOutputStream(path(directory,token,".pending")))){out.writeLong(System.currentTimeMillis());out.writeInt(request);}
        return token;
    }
    public static boolean pending(File directory,String token)throws IOException{
        File file=path(directory,token,".pending");if(!file.isFile())return false;
        requestCode(directory,token);return true;
    }
    public static int requestCode(File directory,String token)throws IOException{
        try(DataInputStream in=new DataInputStream(new FileInputStream(path(directory,token,".pending")))){checkAge(in.readLong());int request=in.readInt();if(request<4201||request>65534||in.read()!=-1)throw new IOException("文件选择状态无效");NEXT_REQUEST.updateAndGet(value->Math.max(value,request+1));return request;}
    }
    /** Called only after successful inspection. The marker is replaced, never the selected file. */
    public static void stage(File directory,String token,byte[] bytes)throws IOException{
        if(bytes==null||bytes.length==0||bytes.length>NativeBackupInspection.MAX_BYTES)throw new IOException("副本大小无效");
        if(Thread.currentThread().isInterrupted())throw new IOException("读取已取消");
        File destination=path(directory,token,".copy");File temporary=File.createTempFile("checking-",".tmp",directory);
        try{
            try(FileOutputStream file=new FileOutputStream(temporary);DataOutputStream out=new DataOutputStream(file)){
                out.writeInt(MAGIC);out.writeLong(System.currentTimeMillis());out.writeInt(bytes.length);out.writeUTF(NativeBackupInspection.sha256(bytes));out.write(bytes);out.flush();file.getFD().sync();
            }
            if(Thread.currentThread().isInterrupted())throw new IOException("读取已取消");
            if(destination.exists()||!temporary.renameTo(destination))throw new IOException("无法保存独立只读副本");
            path(directory,token,".pending").delete();
        }finally{temporary.delete();}
    }
    public static NativeBackupInspection read(File directory,String token)throws IOException{
        File file=path(directory,token,".copy");if(!file.isFile()||file.length()>NativeBackupInspection.MAX_BYTES+128L)throw new IOException("本机只读副本已失效");
        try(DataInputStream in=new DataInputStream(new FileInputStream(file))){
            if(in.readInt()!=MAGIC)throw new IOException("本机副本格式损坏");checkAge(in.readLong());int length=in.readInt();
            if(length<1||length>NativeBackupInspection.MAX_BYTES)throw new IOException("本机副本长度无效");String expected=in.readUTF();if(!expected.matches("[a-f0-9]{64}"))throw new IOException("本机副本指纹无效");
            byte[] bytes=NativeBackupInspection.readBounded(in);if(bytes.length!=length||!expected.equals(NativeBackupInspection.sha256(bytes)))throw new IOException("本机副本已损坏");return NativeBackupInspection.inspect(bytes);
        }
    }
    public static void discard(File directory,String token){for(String extension:new String[]{".copy",".pending"})try{File file=path(directory,token,extension);if(file.isFile())file.delete();}catch(IOException ignored){}}
    public static boolean validToken(String token){return token!=null&&token.matches("[a-f0-9]{8}-(?:[a-f0-9]{4}-){3}[a-f0-9]{12}");}
    public static boolean fresh(File directory,String token){try{File file=path(directory,token,".copy");try(DataInputStream in=new DataInputStream(new FileInputStream(file))){if(in.readInt()!=MAGIC)return false;checkAge(in.readLong());return true;}}catch(IOException error){return false;}}
    private static void cleanupExpired(File directory){File[] files=directory.listFiles();if(files==null)return;long now=System.currentTimeMillis();for(File file:files){String name=file.getName();if(!(name.matches("[a-f0-9-]{36}\\.(copy|pending)")||name.startsWith("checking-")&&name.endsWith(".tmp")))continue;long age=now-file.lastModified();if(age<0||age>TTL_MILLIS)file.delete();}}
    private static File path(File directory,String token,String extension)throws IOException{
        if(!validToken(token))throw new IOException("只读副本标识无效");File root=directory.getCanonicalFile(),candidate=new File(root,token+extension),actual=candidate.getCanonicalFile();if(!root.equals(actual.getParentFile())||!candidate.getName().equals(actual.getName()))throw new IOException("只读副本路径无效");return actual;
    }
    private static void checkAge(long time)throws IOException{long age=System.currentTimeMillis()-time;if(age<0||age>TTL_MILLIS)throw new IOException("只读副本已超过 30 分钟有效期，请重新选择文件");}
}
