package xyz.haoduoyu.personal.offline;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

/** Durable immutable copies in a dedicated app-private filesDir child (not cache or a repository).
 * No delete/update/import/sync API. All readers remain isolated from bad siblings. Orphan temporary
 * files remain accounted for and are reported, never silently deleted or replayed after a crash.
 * The process monitor and OS lock serialize cooperating app writers; the directory must be app-private.
 */
public final class NativeRecoveredTextStore {
    public static final int MAX_ENTRIES=100;
    public static final long MAX_TOTAL_BYTES=32L*1024*1024;
    private static final int MAX_SCAN_ENTRIES=1000;
    private static final String LOCK=".independent-text.lock";
    private static final Object MONITOR=new Object();
    private NativeRecoveredTextStore(){}

    public static String newActionId(){return UUID.randomUUID().toString();}
    public static boolean validActionId(String value){return value!=null && value.matches("[a-f0-9]{8}-[a-f0-9]{4}-4[a-f0-9]{3}-[89ab][a-f0-9]{3}-[a-f0-9]{12}");}
    public static final class MissingCopyException extends IOException {
        private MissingCopyException(){super("尚未找到该标识的已完成独立正文副本；不能据此自动重新提交");}
    }
    public static final class Summary {
        private final String id,label;
        private final long savedAtMillis;
        private final NativeRecoveredText.Kind kind;
        private final int sourceOrdinal,characterCount;
        private Summary(NativeRecoveredText text){id=text.id();label=text.label();savedAtMillis=text.savedAtMillis();kind=text.kind();sourceOrdinal=text.sourceOrdinal();characterCount=text.body().length();}
        public String id(){return id;}
        public String label(){return label;}
        public long savedAtMillis(){return savedAtMillis;}
        public NativeRecoveredText.Kind kind(){return kind;}
        public int sourceOrdinal(){return sourceOrdinal;}
        /** UTF-16 code units, not bytes, graphemes or a truncated preview. */
        public int characterCount(){return characterCount;}
        @Override public String toString(){return label;}
    }
    public static final class Problem {
        private final String id,message;
        private Problem(String id,String message){this.id=id;this.message=message;}
        /** Null for unrecognized filenames. Raw filenames, file contents and paths are never shown. */
        public String id(){return id;}
        public String message(){return message;}
    }
    public static final class Listing {
        private final List<Summary> entries;
        private final List<Problem> problems;
        private Listing(List<Summary> entries,List<Problem> problems){this.entries=Collections.unmodifiableList(new ArrayList<>(entries));this.problems=Collections.unmodifiableList(new ArrayList<>(problems));}
        public List<Summary> entries(){return entries;}
        public List<Problem> problems(){return problems;}
    }

    public static NativeRecoveredText save(File directory,String actionId,NativeBackupInspection inspection,int zeroBasedEntryIndex) throws IOException {
        return save(directory,actionId,inspection,zeroBasedEntryIndex,point -> { });
    }
    /** Package-private deterministic fault injection; no production global hook or alternate inputs. */
    interface Checkpoint {void at(String point) throws IOException;}
    static NativeRecoveredText save(File directory,String actionId,NativeBackupInspection inspection,int index,Checkpoint checkpoint) throws IOException {
        NativeRecoveredText.interrupted();
        NativeRecoveredText candidate=NativeRecoveredText.selection(actionId,inspection,index,System.currentTimeMillis());
        byte[] bytes=candidate.encode();
        // Validate the complete representation before any filesystem write, including UTF-8/checksum.
        if(!candidate.sameSelection(NativeRecoveredText.decode(bytes)))throw error("完整正文预校验失败");
        synchronized(MONITOR) {
            Path root=root(directory,true), target=child(root,actionId+".json");
            Path lock=child(root,LOCK);
            if(Files.exists(lock,LinkOption.NOFOLLOW_LINKS))checkLock(lock);
            try(FileChannel lockChannel=FileChannel.open(lock,StandardOpenOption.CREATE,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS);
                FileLock held=lockChannel.lock()) {
                checkRoot(root);checkLock(lock);NativeRecoveredText.interrupted();
                if(Files.exists(target,LinkOption.NOFOLLOW_LINKS))return existing(root,actionId,candidate);
                Path pending=child(root,"."+actionId+".pending");
                if(Files.exists(pending,LinkOption.NOFOLLOW_LINKS))throw error("本次保留存在未完成记录，结果尚未核实；请保留原标识，不自动重放");
                capacity(root,bytes.length);
                checkpoint.at("before-create");checkRoot(root);NativeRecoveredText.interrupted();
                // CREATE_NEW + NOFOLLOW refuses links and never truncates a previous attempt.
                try(FileChannel out=FileChannel.open(pending,StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS)) {
                    ByteBuffer data=ByteBuffer.wrap(bytes);
                    while(data.hasRemaining()){NativeRecoveredText.interrupted();out.write(data);}
                    out.force(true); // FileChannel is unbuffered: force flushes data and metadata.
                }
                checkpoint.at("after-force");
                NativeRecoveredText staged=readPath(root,pending,actionId);
                if(!candidate.sameSelection(staged) || staged.savedAtMillis()!=candidate.savedAtMillis())throw error("暂存完整正文读回不一致");
                checkpoint.at("before-rename");checkRoot(root);NativeRecoveredText.interrupted();
                // Never REPLACE_EXISTING. Only this app-private writer protocol may mutate this root.
                if(Files.exists(target,LinkOption.NOFOLLOW_LINKS))throw error("副本标识已存在，拒绝覆盖；请按原标识只读核验");
                Files.move(pending,target,StandardCopyOption.ATOMIC_MOVE);
                checkpoint.at("after-rename");
                try(FileChannel parent=FileChannel.open(root,StandardOpenOption.READ)){parent.force(true);}
                NativeRecoveredText result=readPath(root,target,actionId);
                if(!candidate.sameSelection(result) || result.savedAtMillis()!=candidate.savedAtMillis())throw error("保存后完整正文读回不一致，结果尚未核实");
                checkpoint.at("after-readback");NativeRecoveredText.interrupted();return result;
            } catch(IOException failure) {
                if(failure instanceof MissingCopyException || failure instanceof NativeRecoveredText.CopyException)throw failure;
                // Keep committed/partial data for explicit read-only diagnosis, never new-ID replay.
                throw error("独立正文副本未确认保存完成；可能存在已保存或未完成记录，请按原标识只读核验");
            }
        }
    }
    private static NativeRecoveredText existing(Path root,String id,NativeRecoveredText candidate)throws IOException {
        NativeRecoveredText old=readPath(root,child(root,id+".json"),id);
        if(!candidate.sameSelection(old))throw error("同一请求标识对应不同正文或来源，拒绝覆盖");
        return old;
    }
    public static NativeRecoveredText read(File directory,String id)throws IOException {
        if(!validActionId(id))throw error("副本标识无效");
        synchronized(MONITOR){Path root=root(directory,false);if(root==null)throw new MissingCopyException();return readPath(root,child(root,id+".json"),id);}
    }
    public static Listing list(File directory)throws IOException {
        synchronized(MONITOR) {
            NativeRecoveredText.interrupted();Path root=root(directory,false);
            List<Summary> entries=new ArrayList<>();List<Problem> problems=new ArrayList<>();
            if(root==null)return new Listing(entries,problems);
            try(DirectoryStream<Path> paths=Files.newDirectoryStream(root)) {
                int scanned=0;long bytes=0;int records=0;
                for(Path path:paths) {
                    NativeRecoveredText.interrupted();
                    if(++scanned>MAX_SCAN_ENTRIES){problems.add(new Problem(null,"目录条目超过安全检查上限，剩余条目未检查；保存已受限"));break;}
                    String name=path.getFileName().toString(), id=idFromFilename(name);
                    try {
                        if(LOCK.equals(name)){checkLock(path);continue;}
                        BasicFileAttributes attributes=regular(path);records++;bytes=add(bytes,attributes.size());
                        if(id==null){problems.add(new Problem(pendingId(name),"发现未完成或不支持的私有文件，已保留且计入容量；未作为已完成副本"));continue;}
                        entries.add(new Summary(readPath(root,path,id)));
                    }catch(IOException failure){if(Thread.currentThread().isInterrupted())throw failure;problems.add(new Problem(id,"该私有条目无法完整读取或校验，仍保留原文件；未显示为成功副本"));}
                }
                if(records>MAX_ENTRIES || bytes>MAX_TOTAL_BYTES)problems.add(new Problem(null,"私有副本目录超过 100 条或 32 MiB 上限；未删除任何已保留条目，不能继续保存"));
            }
            entries.sort(Comparator.comparingLong(Summary::savedAtMillis).reversed().thenComparing(Summary::id));
            return new Listing(entries,problems);
        }
    }
    private static void capacity(Path root,int newBytes)throws IOException {
        long bytes=0;int count=0,scan=0;
        try(DirectoryStream<Path> paths=Files.newDirectoryStream(root)) {
            for(Path path:paths) {
                NativeRecoveredText.interrupted();if(++scan>MAX_SCAN_ENTRIES)throw error("目录条目过多，无法完整检查容量");
                if(LOCK.equals(path.getFileName().toString())){checkLock(path);continue;}
                BasicFileAttributes a=regular(path);bytes=add(bytes,a.size());count++;
                if(count>=MAX_ENTRIES || bytes>MAX_TOTAL_BYTES-newBytes)throw error("独立正文副本达到 100 条或 32 MiB 上限");
            }
        }
        if(bytes>MAX_TOTAL_BYTES-newBytes)throw error("独立正文副本容量不足");
    }
    private static long add(long total,long size)throws IOException {if(size<0||size>Long.MAX_VALUE-total)throw error("无法可靠计算私有副本容量");return total+size;}
    private static NativeRecoveredText readPath(Path root,Path file,String expectedId)throws IOException {
        checkRoot(root);NativeRecoveredText.interrupted();BasicFileAttributes before;
        try{before=regular(file);}catch(NoSuchFileException absent){throw new MissingCopyException();}
        if(before.size()<1 || before.size()>NativeRecoveredText.MAX_BYTES)throw error("私有正文副本为空或超过 8 MiB");
        ByteArrayOutputStream bytes=new ByteArrayOutputStream((int)before.size());
        try(FileChannel in=FileChannel.open(file,StandardOpenOption.READ,LinkOption.NOFOLLOW_LINKS)) {
            ByteBuffer buffer=ByteBuffer.allocate(8192);int n;
            while((n=in.read(buffer))!=-1){NativeRecoveredText.interrupted();if(n==0)continue;if((long)bytes.size()+n>NativeRecoveredText.MAX_BYTES)throw error("私有正文副本超过 8 MiB");bytes.write(buffer.array(),0,n);buffer.clear();}
        }
        BasicFileAttributes after=regular(file);checkRoot(root);
        if(before.size()!=bytes.size() || before.size()!=after.size() || !before.lastModifiedTime().equals(after.lastModifiedTime())
                || before.fileKey()!=null&&!before.fileKey().equals(after.fileKey()))throw error("读取期间副本发生变化，结果尚未核实");
        NativeRecoveredText result=NativeRecoveredText.decode(bytes.toByteArray());
        if(!expectedId.equals(result.id()))throw error("私有正文副本标识与文件不一致");return result;
    }
    private static Path root(File directory,boolean create)throws IOException {
        if(directory==null)throw error("必须指定独立 App 私有目录");
        Path path=directory.toPath().toAbsolutePath();
        if(!path.equals(path.normalize()) || path.getParent()==null)throw error("私有正文副本目录路径无效");
        checkRoot(path.getParent());
        if(!Files.exists(path,LinkOption.NOFOLLOW_LINKS)) {
            if(!create)return null;Files.createDirectory(path);
        }
        checkRoot(path);return path;
    }
    /** Reject symlinks in every component, not just a canonical-path escape at the final filename. */
    private static void checkRoot(Path root)throws IOException {
        Path current=root.getRoot();
        for(Path component:root){current=current.resolve(component);BasicFileAttributes a=Files.readAttributes(current,BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);if(a.isSymbolicLink()||!a.isDirectory())throw error("私有目录含符号链接或非目录路径，已停止操作");}
    }
    private static Path child(Path root,String name)throws IOException {
        Path child=root.resolve(name);if(!root.equals(child.getParent()) || !child.equals(child.normalize()))throw error("私有副本路径无效");return child;
    }
    private static BasicFileAttributes regular(Path path)throws IOException {
        BasicFileAttributes attributes=Files.readAttributes(path,BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
        if(attributes.isSymbolicLink()||!attributes.isRegularFile())throw error("私有目录含链接或非普通文件，已停止该条目操作");return attributes;
    }
    private static void checkLock(Path path)throws IOException {if(regular(path).size()!=0)throw error("私有副本写入锁文件无效");}
    private static String idFromFilename(String name){if(!name.endsWith(".json"))return null;String id=name.substring(0,name.length()-5);return validActionId(id)?id:null;}
    private static String pendingId(String name){if(!name.startsWith(".")||!name.endsWith(".pending"))return null;String id=name.substring(1,name.length()-8);return validActionId(id)?id:null;}
    private static IOException error(String message){return NativeRecoveredText.invalid(message);}
}
