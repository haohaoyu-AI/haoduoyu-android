package xyz.haoduoyu.personal.memos;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;

/** Bounded, app-private recovery copies survive a full or malformed core database. Never uploaded. */
public final class MemoDraftJournal {
    private static final Object LOCK=new Object();
    private static final int MAX_FILE=8*1024*1024;
    private static final long MAX_TOTAL=32L*1024*1024;
    private final File directory;
    public MemoDraftJournal(File directory){this.directory=directory;}
    public static String hash(String text){try{byte[] bytes=MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));StringBuilder value=new StringBuilder();for(byte part:bytes)value.append(String.format(java.util.Locale.ROOT,"%02x",part&255));return value.toString();}catch(Exception failure){throw new IllegalStateException(failure);}}
    private File path(String slot){return new File(directory,hash(slot)+".json");}
    public void write(String slot,String value)throws IOException {synchronized(LOCK){
        byte[] bytes=value.getBytes(StandardCharsets.UTF_8);if(bytes.length>MAX_FILE)throw new IOException("恢复副本超过安全容量；输入仍在编辑框中，请先复制保留");
        if(!directory.isDirectory()&&!directory.mkdirs())throw new IOException("本机恢复目录无法写入；请保持编辑页面并复制保留");
        File target=path(slot);long total=bytes.length;File[] files=directory.listFiles();if(files==null)throw new IOException("无法读取恢复目录");
        for(File item:files)if(!item.equals(target))total+=item.length();
        if(total>MAX_TOTAL)throw new IOException("本机恢复副本已达安全容量；未删除已有草稿，请先复制输入");
        File temporary=new File(directory,target.getName()+".tmp");
        try(FileOutputStream out=new FileOutputStream(temporary)){out.write(bytes);out.getFD().sync();}
        try{Files.move(temporary.toPath(),target.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);}
        catch(java.nio.file.AtomicMoveNotSupportedException unsupported){Files.move(temporary.toPath(),target.toPath(),StandardCopyOption.REPLACE_EXISTING);}
    }}
    public boolean exists(String slot){synchronized(LOCK){return path(slot).isFile();}}
    public String read(String slot)throws IOException {synchronized(LOCK){File file=path(slot);if(!file.isFile())return "";if(file.length()>MAX_FILE)throw new IOException("恢复副本长度异常，原文件保留");byte[] bytes=Files.readAllBytes(file.toPath());return StandardCharsets.UTF_8.newDecoder().onMalformedInput(java.nio.charset.CodingErrorAction.REPORT).onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT).decode(java.nio.ByteBuffer.wrap(bytes)).toString();}}
    public void clearIfMatches(String slot,String expected)throws IOException {synchronized(LOCK){File file=path(slot);if(file.isFile()&&read(slot).equals(expected)&&!file.delete())throw new IOException("已保存正文；恢复副本暂未清理，内容仍保留");}}
}
