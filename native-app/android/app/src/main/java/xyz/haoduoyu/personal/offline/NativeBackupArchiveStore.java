package xyz.haoduoyu.personal.offline;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

/** Immutable whole-file archives, NOT a restore/import/repository. Owns only these two private
 * filesDir children. Canonicalize only the trusted filesDir parent at the Android boundary.
 * All unknown, corrupt and partial files consume capacity; no eviction or submission replay.
 * Assumes an app-private directory and cooperating writers, not a hostile filesystem actor.
 * Source, path, unknown field and credential text is never interpolated into errors or summaries. */
public final class NativeBackupArchiveStore {
    public static final String DIRECTORY_NAME="independent-backup-archives";
    public static final String PREPARATION_DIRECTORY_NAME="independent-backup-preparation";
    public static final int MAX_SOURCE_BYTES=40*1024*1024, MAX_ENTRIES=8;
    public static final int HEADER_BYTES=128;
    /** Preparation is separately capped at one source file plus its fixed header. */
    public static final long MAX_PREPARATION_BYTES=(long)MAX_SOURCE_BYTES+HEADER_BYTES;
    public static final long MAX_TOTAL_BYTES=256L*1024*1024;
    public static final long PREPARATION_TTL_MILLIS=24L*60*60*1000;
    private static final int MAX_SCAN_ENTRIES=1024;
    private static final String LOCK=".whole-backup.lock", SUFFIX=".hdbarchive", PREP_SUFFIX=".hdbprepare";
    private static final Object MONITOR=new Object();
    private NativeBackupArchiveStore(){}
    public static String newActionId(){return UUID.randomUUID().toString();}
    public static boolean validActionId(String id){return id!=null&&id.matches("[a-f0-9]{8}-[a-f0-9]{4}-4[a-f0-9]{3}-[89ab][a-f0-9]{3}-[a-f0-9]{12}");}
    public static final class MissingCopyException extends IOException {
        private MissingCopyException(){super("未找到该标识的完整副本；不能据此自动更换标识或重放提交");}
    }
    public static final class Prepared implements AutoCloseable {
        private final File directory;private final String token;private final NativeBackupArchive metadata;private final long preparedAt;
        private Prepared(File directory,Decoded decoded){this.directory=directory;token=decoded.archive.id();metadata=decoded.archive;preparedAt=decoded.preparedAt;}
        public String id(){return token;}
        public NativeBackupArchive metadata(){return metadata;}
        public long preparedAtMillis(){return preparedAt;}
        /** Explicit cancellation only. Does not inspect/delete anything in the permanent directory.
         * A submitted save task owns this handle until its finally block; do not close it on rotation. */
        @Override public void close()throws IOException{discardPrepared(directory,token);}
    }
    public static final class Problem {
        private final String id,message;private Problem(String id,String message){this.id=id;this.message=message;}
        public String id(){return id;}public String message(){return message;}
    }
    public static final class Listing {
        private final List<NativeBackupArchive> entries;private final List<Problem> problems;
        private Listing(List<NativeBackupArchive> entries,List<Problem> problems){this.entries=Collections.unmodifiableList(new ArrayList<>(entries));this.problems=Collections.unmodifiableList(new ArrayList<>(problems));}
        public List<NativeBackupArchive> entries(){return entries;}public List<Problem> problems(){return problems;}
    }
    interface Checkpoint {void at(String point)throws IOException;}

    /** Copies a selected stream once, without closing it, into a separate private staging area.
     * The caller persists token before reading the URI; reopening uses the token, never the URI.
     * Failed/expired staging is retained for explicit cancellation, and counts toward the budget. */
    public static Prepared prepare(File directory,String token,InputStream input)throws IOException {
        validateId(token);if(input==null)throw error("无法打开所选原文件");
        synchronized(MONITOR){
            Path root=root(directory,true,true);Path lock=child(root,LOCK);checkExistingLock(lock);
            try(FileChannel channel=FileChannel.open(lock,StandardOpenOption.CREATE,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS);FileLock held=channel.lock()){
                checkLock(lock);Path target=child(root,token+PREP_SUFFIX),pending=child(root,"."+token+".pending");
                if(Files.exists(target,LinkOption.NOFOLLOW_LINKS)||Files.exists(pending,LinkOption.NOFOLLOW_LINKS))throw error("准备标识已存在，请只读检查或明确取消，不重新读取来源");
                long available=capacity(root,0,true);if(available<=HEADER_BYTES)throw error("准备空间不足，请明确取消不再需要的准备副本");
                long preparedAt=System.currentTimeMillis();long length=0;MessageDigest sha=digest();
                try(FileChannel out=FileChannel.open(pending,StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS)){
                    write(out,new byte[HEADER_BYTES]);byte[] buffer=new byte[8192];int n;
                    while((n=readSome(input,buffer))!=-1){interrupted();if(length+n>MAX_SOURCE_BYTES||length+n+HEADER_BYTES>available)throw error("原文件超过 40 MiB 或私有准备容量上限");write(out,buffer,n);sha.update(buffer,0,n);length+=n;}
                    if(length==0)throw error("原文件为空");out.position(0);write(out,header(token,preparedAt,length,sha.digest(),true));out.force(true);
                }
                Decoded checked=readPath(root,pending,token,true,false);fresh(checked.preparedAt);
                if(Files.exists(target,LinkOption.NOFOLLOW_LINKS))throw error("准备标识已存在，拒绝覆盖");
                checkRoot(root);Files.move(pending,target,StandardCopyOption.ATOMIC_MOVE);forceDirectory(root);
                return new Prepared(directory,readPath(root,target,token,true,false));
            }catch(IOException failure){throw sanitized(failure,"原文件准备未确认完成，请按原标识只读检查或明确取消准备");}
        }
    }
    public static Prepared reopenPrepared(File directory,String token)throws IOException {
        validateId(token);synchronized(MONITOR){Path root=root(directory,false,true);if(root==null)throw new MissingCopyException();
            Decoded decoded=readPath(root,child(root,token+PREP_SUFFIX),token,true,false);fresh(decoded.preparedAt);return new Prepared(directory,decoded);}
    }
    public static byte[] readPreparedOriginal(File directory,String token)throws IOException {
        validateId(token);synchronized(MONITOR){Path root=root(directory,false,true);if(root==null)throw new MissingCopyException();
            Decoded decoded=readPath(root,child(root,token+PREP_SUFFIX),token,true,true);fresh(decoded.preparedAt);return decoded.bytes;}
    }
    /** Only caller-identified temporary files are removed. No automatic TTL deletion or eviction. */
    public static void discardPrepared(File directory,String token)throws IOException {
        validateId(token);synchronized(MONITOR){Path root=root(directory,false,true);if(root==null)return;Path lock=child(root,LOCK);checkExistingLock(lock);
            try(FileChannel channel=FileChannel.open(lock,StandardOpenOption.CREATE,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS);FileLock held=channel.lock()){
                checkLock(lock);for(String name:new String[]{token+PREP_SUFFIX,"."+token+".pending"}){Path path=child(root,name);if(Files.exists(path,LinkOption.NOFOLLOW_LINKS)){regular(path);checkRoot(root);Files.delete(path);}}forceDirectory(root);
            }catch(IOException failure){throw sanitized(failure,"准备副本取消未完成；已保存的独立副本未删除");}
        }
    }
    public static NativeBackupArchive save(File directory,String actionId,Prepared prepared)throws IOException{return save(directory,actionId,prepared,point->{});}
    static NativeBackupArchive save(File directory,String actionId,Prepared prepared,Checkpoint checkpoint)throws IOException {
        validateId(actionId);if(prepared==null)throw error("缺少完整准备副本");
        synchronized(MONITOR){
            interrupted();Path sourceRoot=root(prepared.directory,false,true);if(sourceRoot==null)throw new MissingCopyException();
            Path source=child(sourceRoot,prepared.id()+PREP_SUFFIX);Decoded candidate=readPath(sourceRoot,source,prepared.id(),true,false);fresh(candidate.preparedAt);
            if(!sameSource(candidate.archive,prepared.metadata))throw error("准备副本与当前确认的原文件不一致");
            Path root=root(directory,true,false),target=child(root,actionId+SUFFIX),pending=child(root,"."+actionId+".pending"),lock=child(root,LOCK);checkExistingLock(lock);
            try(FileChannel lockChannel=FileChannel.open(lock,StandardOpenOption.CREATE,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS);FileLock held=lockChannel.lock()){
                checkLock(lock);checkRoot(root);interrupted();
                if(Files.exists(target,LinkOption.NOFOLLOW_LINKS)){
                    NativeBackupArchive previous=readPath(root,target,actionId,false,false).archive;
                    if(!sameSource(previous,candidate.archive)||!samePayload(source,target,candidate.archive.sourceLength()))throw error("同一请求标识对应不同原文件，拒绝覆盖");return previous;
                }
                if(Files.exists(pending,LinkOption.NOFOLLOW_LINKS))throw error("原标识存在未完成记录，结果未知；请只读核验，不自动重放");
                // Complete SHA AND exact byte comparison: a matching digest alone is never identity.
                NativeBackupArchive duplicate=findMatching(root,source,candidate.archive);if(duplicate!=null)return duplicate;
                capacity(root,HEADER_BYTES+candidate.archive.sourceLength(),false);checkpoint.at("before-create");checkRoot(root);interrupted();
                long savedAt=System.currentTimeMillis();
                try(FileChannel out=FileChannel.open(pending,StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS);
                    FileChannel in=FileChannel.open(source,StandardOpenOption.READ,LinkOption.NOFOLLOW_LINKS)){
                    write(out,header(actionId,savedAt,candidate.archive.sourceLength(),unhex(candidate.archive.sourceSha256()),false));
                    checkpoint.at("after-header");in.position(HEADER_BYTES);copyChannel(in,out,candidate.archive.sourceLength());out.force(true);
                }
                checkpoint.at("after-force");Decoded staged=readPath(root,pending,actionId,false,false);
                if(!sameSource(staged.archive,candidate.archive)||!samePayload(source,pending,candidate.archive.sourceLength()))throw error("整份副本暂存读回不一致");
                checkpoint.at("before-rename");checkRoot(root);interrupted();if(Files.exists(target,LinkOption.NOFOLLOW_LINKS))throw error("副本标识已存在，拒绝覆盖");
                Files.move(pending,target,StandardCopyOption.ATOMIC_MOVE);checkpoint.at("after-rename");forceDirectory(root);
                NativeBackupArchive result=readPath(root,target,actionId,false,false).archive;
                if(!sameSource(result,candidate.archive)||result.savedAtMillis()!=savedAt||!samePayload(source,target,candidate.archive.sourceLength()))throw error("保存后整份原文件读回不一致");
                checkpoint.at("after-readback");interrupted();return result;
            }catch(IOException failure){throw sanitized(failure,"整份副本未确认保存完成；保留原标识只读核验，不自动更换标识重试");}
        }
    }
    public static NativeBackupArchive read(File directory,String id)throws IOException {
        validateId(id);synchronized(MONITOR){Path root=root(directory,false,false);if(root==null)throw new MissingCopyException();return readPath(root,child(root,id+SUFFIX),id,false,false).archive;}
    }
    /** Allocates exactly sourceLength bytes (<=40 MiB), plus scanner's bounded small-key budget.
     * Nothing is returned until full header, UTF-8, JSON, length and SHA validation passes. */
    public static byte[] readOriginal(File directory,String id)throws IOException {
        validateId(id);synchronized(MONITOR){Path root=root(directory,false,false);if(root==null)throw new MissingCopyException();return readPath(root,child(root,id+SUFFIX),id,false,true).bytes;}
    }
    /** Verifies BEFORE emitting anything; uses <=40 MiB source buffer. Does not open, truncate,
     * flush or close the destination. Destination write failures can leave partial output there.
     * A UI should call readOriginal BEFORE opening a document-provider output stream. */
    public static void exportOriginal(File directory,String id,OutputStream destination)throws IOException {
        if(destination==null)throw error("缺少导出目的地");byte[] bytes=readOriginal(directory,id);interrupted();destination.write(bytes);
    }
    public static Listing list(File directory)throws IOException{return listDirectory(directory,false);}
    /** Expired preparations remain listed as problems until explicit token cancellation. */
    public static Listing listPrepared(File directory)throws IOException{return listDirectory(directory,true);}
    private static Listing listDirectory(File directory,boolean preparation)throws IOException {
        synchronized(MONITOR){Path root=root(directory,false,preparation);List<NativeBackupArchive> entries=new ArrayList<>();List<Problem> problems=new ArrayList<>();if(root==null)return new Listing(entries,problems);
            int scan=0,count=0;long bytes=0;
            try(DirectoryStream<Path> paths=Files.newDirectoryStream(root)){
                for(Path path:paths){interrupted();if(++scan>MAX_SCAN_ENTRIES){problems.add(new Problem(null,"目录条目超过安全检查上限，剩余条目未检查；保存已受限"));break;}
                    String name=path.getFileName().toString(),id=idFrom(name,preparation?PREP_SUFFIX:SUFFIX);
                    try{
                        if(LOCK.equals(name)){checkLock(path);continue;}BasicFileAttributes a=regular(path);bytes=add(bytes,a.size());count++;
                        if(id==null){problems.add(new Problem(pendingId(name),"未完成或不支持的私有文件仍保留并计入容量，未视为保存成功"));continue;}
                        Decoded decoded=readPath(root,path,id,preparation,false);if(preparation)fresh(decoded.preparedAt);entries.add(decoded.archive);
                    }catch(IOException bad){if(Thread.currentThread().isInterrupted())throw bad;problems.add(new Problem(id==null?pendingId(name):id,"该条目无法完整校验，已保留；不影响其他完整副本显示"));}
                }
            }catch(IOException failure){throw sanitized(failure,"无法完整读取私有副本目录");}
            if(count>(preparation?1:MAX_ENTRIES)||bytes>(preparation?MAX_PREPARATION_BYTES:MAX_TOTAL_BYTES))problems.add(new Problem(null,"私有目录超过容量上限；未删除任何文件，不能继续保存"));
            entries.sort(Comparator.comparingLong(NativeBackupArchive::savedAtMillis).reversed().thenComparing(NativeBackupArchive::id));return new Listing(entries,problems);
        }
    }
    private static NativeBackupArchive findMatching(Path root,Path source,NativeBackupArchive candidate)throws IOException {
        try(DirectoryStream<Path> paths=Files.newDirectoryStream(root)){int scanned=0;for(Path path:paths){
            if(++scanned>MAX_SCAN_ENTRIES)throw error("目录条目超过安全检查上限");String id=idFrom(path.getFileName().toString(),SUFFIX);if(id==null)continue;
            NativeBackupArchive previous;try{previous=readPath(root,path,id,false,false).archive;}catch(IOException bad){if(Thread.currentThread().isInterrupted())throw bad;continue;}
            if(sameSource(previous,candidate)&&samePayload(source,path,candidate.sourceLength()))return previous;
        }}return null;
    }
    private static long capacity(Path root,long incoming,boolean preparation)throws IOException {
        long limit=preparation?MAX_PREPARATION_BYTES:MAX_TOTAL_BYTES,total=0;int count=0,scanned=0;
        try(DirectoryStream<Path> paths=Files.newDirectoryStream(root)){for(Path path:paths){interrupted();if(++scanned>MAX_SCAN_ENTRIES)throw error("目录条目超过安全检查上限");
            if(LOCK.equals(path.getFileName().toString())){checkLock(path);continue;}total=add(total,regular(path).size());count++;
            if(count>=(preparation?1:MAX_ENTRIES)||total>limit-incoming)throw error("已达私有副本数量或容量上限；没有自动删除原文件");
        }}if(total>limit-incoming)throw error("私有副本容量不足");return limit-total;
    }
    private static final class Decoded {final NativeBackupArchive archive;final long preparedAt;final byte[] bytes;Decoded(NativeBackupArchive a,long p,byte[] bytes){archive=a;preparedAt=p;this.bytes=bytes;}}
    private static Decoded readPath(Path root,Path file,String expectedId,boolean preparation,boolean materialize)throws IOException {
        interrupted();checkRoot(root);BasicFileAttributes before;
        try{before=regular(file);}catch(NoSuchFileException absent){throw new MissingCopyException();}
        if(before.size()<HEADER_BYTES+1L||before.size()>HEADER_BYTES+(long)MAX_SOURCE_BYTES)throw error("整份副本为空、被截断或超过上限");
        try(FileChannel channel=FileChannel.open(file,StandardOpenOption.READ,LinkOption.NOFOLLOW_LINKS)){
            byte[] header=new byte[HEADER_BYTES];readFully(channel,header);DataInputStream data=new DataInputStream(new ByteArrayInputStream(header));
            byte[] magic=new byte[8];data.readFully(magic);if(!Arrays.equals(magic,(preparation?"HDBPREP1":"HDBARCH1").getBytes(StandardCharsets.US_ASCII))||data.readInt()!=1)throw error("独立副本容器格式无效");
            byte[] rawId=new byte[36];data.readFully(rawId);String id=new String(rawId,StandardCharsets.US_ASCII);validateId(id);if(!expectedId.equals(id))throw error("副本标识与文件不一致");
            long timestamp=data.readLong(),length=data.readLong();byte[] expectedSha=new byte[32],headerSha=new byte[32];data.readFully(expectedSha);data.readFully(headerSha);
            if(timestamp<=0||length<1||length>MAX_SOURCE_BYTES||length+HEADER_BYTES!=before.size()||!MessageDigest.isEqual(headerSha,digest().digest(Arrays.copyOf(header,96))))throw error("副本头或长度校验失败");
            byte[] bytes=null;NativeBackupArchive.Statistics statistics;MessageDigest sha=digest();
            if(materialize){bytes=new byte[(int)length];readFully(channel,bytes);if(channel.read(ByteBuffer.allocate(1))!=-1)throw error("副本长度改变");sha.update(bytes);statistics=NativeBackupArchiveScanner.scan(new ByteArrayInputStream(bytes));}
            else{DigestInputStream input=new DigestInputStream(Channels.newInputStream(channel),sha);statistics=NativeBackupArchiveScanner.scan(input);if(channel.position()!=before.size())throw error("原文件长度检查未完成");}
            if(!MessageDigest.isEqual(expectedSha,sha.digest()))throw error("原文件 SHA-256 校验失败，拒绝提供部分内容");
            BasicFileAttributes after=regular(file);checkRoot(root);if(!stable(before,after))throw error("读取期间副本改变，结果未知");
            return new Decoded(new NativeBackupArchive(id,preparation?0:timestamp,length,hex(expectedSha),statistics),preparation?timestamp:0,bytes);
        }catch(IOException failure){throw sanitized(failure,"整份副本无法完整读取或校验，未提供部分内容");}
    }
    private static byte[] header(String id,long timestamp,long length,byte[] sha,boolean preparation)throws IOException {
        ByteArrayOutputStream bytes=new ByteArrayOutputStream(HEADER_BYTES);DataOutputStream out=new DataOutputStream(bytes);
        out.write((preparation?"HDBPREP1":"HDBARCH1").getBytes(StandardCharsets.US_ASCII));out.writeInt(1);out.write(id.getBytes(StandardCharsets.US_ASCII));out.writeLong(timestamp);out.writeLong(length);out.write(sha);out.flush();out.write(digest().digest(bytes.toByteArray()));out.flush();return bytes.toByteArray();
    }
    private static boolean sameSource(NativeBackupArchive a,NativeBackupArchive b){return a.sourceLength()==b.sourceLength()&&a.sourceSha256().equals(b.sourceSha256());}
    private static boolean samePayload(Path a,Path b,long length)throws IOException {
        BasicFileAttributes aa=regular(a),bb=regular(b);boolean same=true;
        try(FileChannel x=FileChannel.open(a,StandardOpenOption.READ,LinkOption.NOFOLLOW_LINKS);FileChannel y=FileChannel.open(b,StandardOpenOption.READ,LinkOption.NOFOLLOW_LINKS)){
            x.position(HEADER_BYTES);y.position(HEADER_BYTES);byte[] xb=new byte[8192],yb=new byte[8192];long left=length;
            while(left>0){interrupted();int n=(int)Math.min(left,xb.length);readFully(x,xb,n);readFully(y,yb,n);for(int i=0;i<n;i++)if(xb[i]!=yb[i])same=false;left-=n;}
            if(x.read(ByteBuffer.allocate(1))!=-1||y.read(ByteBuffer.allocate(1))!=-1)same=false;
        }if(!stable(aa,regular(a))||!stable(bb,regular(b)))throw error("比较期间原文件改变");return same;
    }
    private static void copyChannel(FileChannel in,FileChannel out,long length)throws IOException {
        ByteBuffer buffer=ByteBuffer.allocate(8192);long total=0;int n;while((n=in.read(buffer))!=-1){interrupted();if(n==0)continue;if(total+n>length)throw error("准备原文件长度改变");buffer.flip();while(buffer.hasRemaining())out.write(buffer);buffer.clear();total+=n;}if(total!=length)throw error("准备原文件被截断");
    }
    private static void readFully(FileChannel channel,byte[] bytes)throws IOException{readFully(channel,bytes,bytes.length);}
    private static void readFully(FileChannel channel,byte[] bytes,int count)throws IOException {ByteBuffer buffer=ByteBuffer.wrap(bytes,0,count);while(buffer.hasRemaining()){interrupted();if(channel.read(buffer)<0)throw error("原文件被截断");}}
    private static void write(FileChannel channel,byte[] bytes)throws IOException{write(channel,bytes,bytes.length);}
    private static void write(FileChannel channel,byte[] bytes,int count)throws IOException{ByteBuffer buffer=ByteBuffer.wrap(bytes,0,count);while(buffer.hasRemaining()){interrupted();channel.write(buffer);}}
    private static int readSome(InputStream in,byte[] bytes)throws IOException{int n=in.read(bytes);if(n==0){int one=in.read();if(one<0)return -1;bytes[0]=(byte)one;return 1;}return n;}
    private static Path root(File directory,boolean create,boolean preparation)throws IOException {
        if(directory==null)throw error("必须指定独立 App 私有目录");Path path=directory.toPath().toAbsolutePath();
        if(!path.equals(path.normalize())||path.getParent()==null||!(preparation?PREPARATION_DIRECTORY_NAME:DIRECTORY_NAME).equals(path.getFileName().toString()))throw error("独立副本私有目录路径无效");
        try{checkRoot(path.getParent());if(!Files.exists(path,LinkOption.NOFOLLOW_LINKS)){if(!create)return null;Files.createDirectory(path);}checkRoot(path);return path;}
        catch(IOException bad){throw sanitized(bad,"独立副本私有目录不可用");}
    }
    private static void checkRoot(Path path)throws IOException {try{Path current=path.getRoot();for(Path component:path){current=current.resolve(component);BasicFileAttributes a=Files.readAttributes(current,BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);if(a.isSymbolicLink()||!a.isDirectory())throw error("私有目录含链接或非目录路径");}}catch(IOException bad){throw sanitized(bad,"私有目录无法安全访问");}}
    private static Path child(Path root,String name)throws IOException{Path child=root.resolve(name);if(!root.equals(child.getParent())||!child.equals(child.normalize()))throw error("私有副本路径无效");return child;}
    private static BasicFileAttributes regular(Path path)throws IOException {
        try{BasicFileAttributes a=Files.readAttributes(path,BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);if(a.isSymbolicLink()||!a.isRegularFile())throw error("私有条目为链接或非普通文件");
        // Unix providers expose hard-link counts. Providers without this optional view still reject
        // all symlinks; the app-private directory is the trust boundary on those providers.
        try{Object n=Files.getAttribute(path,"unix:nlink",LinkOption.NOFOLLOW_LINKS);if(n instanceof Number&&((Number)n).longValue()!=1)throw error("私有条目包含硬链接");}
        catch(UnsupportedOperationException|IllegalArgumentException unsupported){}
        return a;}catch(NoSuchFileException absent){throw absent;}catch(IOException bad){throw sanitized(bad,"私有条目无法安全访问");}
    }
    private static boolean stable(BasicFileAttributes a,BasicFileAttributes b){return a.size()==b.size()&&a.lastModifiedTime().equals(b.lastModifiedTime())&&(a.fileKey()==null||a.fileKey().equals(b.fileKey()));}
    private static void checkExistingLock(Path path)throws IOException{if(Files.exists(path,LinkOption.NOFOLLOW_LINKS))checkLock(path);}
    private static void checkLock(Path path)throws IOException{if(regular(path).size()!=0)throw error("私有写入锁无效");}
    private static void forceDirectory(Path root)throws IOException{try(FileChannel channel=FileChannel.open(root,StandardOpenOption.READ)){channel.force(true);}}
    private static void fresh(long time)throws IOException {long age=System.currentTimeMillis()-time;if(age<0||age>PREPARATION_TTL_MILLIS)throw error("准备副本已超过 24 小时或时间异常；请明确取消后重新选择，不自动重放");}
    private static void validateId(String id)throws IOException{if(!validActionId(id))throw error("副本标识无效");}
    private static String idFrom(String name,String suffix){if(!name.endsWith(suffix))return null;String id=name.substring(0,name.length()-suffix.length());return validActionId(id)?id:null;}
    private static String pendingId(String name){if(!name.startsWith(".")||!name.endsWith(".pending"))return null;String id=name.substring(1,name.length()-8);return validActionId(id)?id:null;}
    private static long add(long a,long b)throws IOException{if(b<0||b>Long.MAX_VALUE-a)throw error("容量无法可靠计算");return a+b;}
    private static MessageDigest digest()throws IOException{try{return MessageDigest.getInstance("SHA-256");}catch(NoSuchAlgorithmException impossible){throw error("设备不支持 SHA-256");}}
    private static String hex(byte[] bytes){StringBuilder out=new StringBuilder(bytes.length*2);for(byte b:bytes){out.append(Character.forDigit((b>>>4)&15,16));out.append(Character.forDigit(b&15,16));}return out.toString();}
    private static byte[] unhex(String value){byte[] bytes=new byte[value.length()/2];for(int i=0;i<bytes.length;i++)bytes[i]=(byte)((Character.digit(value.charAt(i*2),16)<<4)|Character.digit(value.charAt(i*2+1),16));return bytes;}
    private static IOException error(String reason){return new ArchiveException(reason+"；未覆盖或合并活动资料");}
    private static final class ArchiveException extends IOException{ArchiveException(String reason){super(reason);}}
    private static IOException sanitized(IOException failure,String fallback){return failure instanceof ArchiveException||failure instanceof MissingCopyException?failure:error(fallback);}
    private static void interrupted()throws IOException{if(Thread.currentThread().isInterrupted())throw error("操作已取消，请按原标识只读核验结果");}
}
