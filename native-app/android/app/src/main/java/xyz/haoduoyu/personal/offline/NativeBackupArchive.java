package xyz.haoduoyu.personal.offline;

/** A non-executable, app-private archive of the COMPLETE original bytes of a supported native backup file.
 * No source account, permission, operation or content is exposed as executable state. */
public final class NativeBackupArchive {
    public static final String NOTICE = "基础格式通过仅表示已检查的 JSON 格式与基础容器符合要求，不是完整回导验证。\n"
            + "SHA-256 只用于检查本机副本完整性，不认证来源，也不证明内容真实、最新或未被伪造。\n"
            + "完整原文件（含未知字段、队列及旧授权元数据）独立保留，但不会执行、继承授权、覆盖或合并活动资料。\n"
            + "原生备份不是完整 App 备份。正文查看有更小的显示预算；查看失败不会截断或删除整份副本。";
    private final String id, sha;
    private final long savedAt, length;
    private final Statistics statistics;
    NativeBackupArchive(String id,long savedAt,long length,String sha,Statistics statistics) {
        this.id=id;this.savedAt=savedAt;this.length=length;this.sha=sha;this.statistics=statistics;
    }
    public String id(){return id;}
    /** Zero for a preparation; only permanent archives have a save timestamp. */
    public long savedAtMillis(){return savedAt;}
    public long sourceLength(){return length;}
    public String sourceSha256(){return sha;}
    public Statistics statistics(){return statistics;}
    public String summary(){return "整份原文件独立副本 · 基础格式通过\n文件记载导出时间："+statistics.exportedAt()
            +"\n原文件："+length+" 字节\nSHA-256："+sha+"\n"+statistics.coverageSummary()+"\n安全上限：原文件 40 MiB，64 层，100 万节点，单容器 10 万项，字段名 4096 字符、累计字段名 2 Mi 字符。\n已保留副本最多 8 份、总计 256 MiB（含容器、坏文件及未完成暂存）；准备另需最多约 40 MiB，最多 1 份。\n"+NOTICE;}
    public static final class Statistics {
        private final String exportedAt,format,module,identity;
        private final int entities,drafts,conflicts,operations,unknown,nodes;
        Statistics(String time,int entities,int drafts,int conflicts,int operations,int unknown,int nodes){
            this("haoduoyu-native-backup", time, entities, drafts, conflicts, operations, unknown, nodes, "", "");
        }
        Statistics(String format,String time,int entities,int drafts,int conflicts,int operations,int unknown,int nodes,String module,String identity){
            this.format=format;this.module=module;this.identity=identity;exportedAt=time;this.entities=entities;this.drafts=drafts;this.conflicts=conflicts;this.operations=operations;this.unknown=unknown;this.nodes=nodes;
        }
        public String exportedAt(){return exportedAt;}
        public String format(){return format;}
        public boolean hasCore(){return "haoduoyu-native-backup".equals(format);}
        public String module(){return module;}
        public String identity(){return identity;}
        public String coverageSummary(){
            if(hasCore())return "实体 "+entities+" · 草稿槽 "+drafts+" · 冲突 "+conflicts+" · 主队列 "+operations+"\n未解释的 state 字段："+unknown;
            String name="review".equals(module)?"复盘账号":"ai_reports".equals(module)?"AI 日报集合":"reminders".equals(module)?"提醒日期":"诊断来源及历史";
            return "部分范围备份：仅含所选"+name+"。\n核心记录未包含；同模块其他单元及其他模块未包含、未检查。\n范围仅是文件声明；完整语义与正文须另行核验，不代表完整 App 备份。";
        }
        public int entityCount(){return entities;}
        public int draftCount(){return drafts;}
        public int conflictCount(){return conflicts;}
        public int operationCount(){return operations;}
        public int unknownStateFieldCount(){return unknown;}
        public int nodeCount(){return nodes;}
    }
}
