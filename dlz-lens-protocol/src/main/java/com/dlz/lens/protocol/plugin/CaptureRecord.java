package com.dlz.lens.protocol.plugin;

import lombok.Getter;
import lombok.Setter;

import com.dlz.lens.protocol.model.*;
import com.fasterxml.jackson.annotation.JsonIgnore;

import java.util.*;

/**
 * 采集记录：继承 {@link EventRecord}，额外承载采集过程中临时使用的内部字段与方法。
 *
 * <p>内部字段均标记为 {@code transient} 且 {@code @JsonIgnore}，
 * 只在采集侧内存中使用，不参与序列化上报，避免把原始参数数组、原始堆栈等大对象/敏感对象传出。</p>
 *
 * <p>主要能力：</p>
 * <ul>
 *   <li>保存 PreparedStatement 的原始参数数组，供后续格式化/回填；</li>
 *   <li>保存原始堆栈，供消费端按需解析调用方；</li>
 *   <li>把业务异常（及其 cause / suppressed）转换为有界的异常图。</li>
 * </ul>
 */
@Setter
public class CaptureRecord extends EventRecord {
    /** 原始参数数组（临时保留，不序列化） */
    @Getter @JsonIgnore private transient Object[] paramArray;
    /** 原始堆栈（临时保留，不序列化） */
    @JsonIgnore private transient StackTraceElement[] rawStackTrace;
    /** 采集调用栈时需要跳过的栈帧深度 */
    @Getter @JsonIgnore private transient int stackSkipDepth;
    /** 是否为优先记录（例如失败/慢调用） */
    @Getter @JsonIgnore private transient boolean priority;
    /** 调用栈采集策略标识 */
    @Getter @JsonIgnore private transient String captureStackStrategy;
    /** 采样决策结果缓存（null 表示尚未决策） */
    @Getter @JsonIgnore private transient Boolean captureSamplingDecision;

    /** 获取原始堆栈（未做转换的 StackTraceElement 数组） */
    public StackTraceElement[] getRawStackTrace() {
        return rawStackTrace;
    }

    /** 清空原始参数数组引用，便于尽早释放参数对象、避免内存泄漏 */
    public void clearParamArray() {
        this.paramArray = null;
    }

    /**
     * 标记本次操作为失败，并把异常整理成有界异常图写入记录。
     *
     * <p>处理规则：</p>
     * <ul>
     *   <li>success 置为 false；</li>
     *   <li>errorType 记录异常简单类名，errorMessage 取消息（超过 1000 字符截断）；</li>
     *   <li>递归展开 cause 与 suppressed 异常，最多 8 个节点、每个异常最多 40 帧堆栈；</li>
     *   <li>若发生截断（节点数/堆栈长度/消息长度超限），置 exceptionTruncated 标记。</li>
     * </ul>
     *
     * @param t 业务异常；为 null 时仅标记 success=false
     */
    public void markFailed(Throwable t) {
        setSuccess(false);
        if (t == null) return;
        setErrorType(t.getClass().getSimpleName());
        String msg = t.getMessage();
        setErrorMessage(msg != null && msg.length() > 1000 ? msg.substring(0, 1000) : msg);
        setExceptionDetails(new ArrayList<>());
        setExceptionTruncated(false);
        captureException(t, "root", -1, new IdentityHashMap<Throwable, Boolean>());
    }

    /**
     * 递归采集异常节点（内部方法）。
     *
     * <p>使用 {@link IdentityHashMap}（按对象身份）避免异常环导致死循环；
     * 节点数达到 8 时提前截断并置标记。</p>
     *
     * @param error    当前异常
     * @param relation 与父节点的关系：root / cause / suppressed
     * @param parent   父节点在列表中的下标，-1 表示根
     * @param seen     已访问异常集合（按引用去重）
     */
    private void captureException(
            Throwable error, String relation, int parent, Map<Throwable, Boolean> seen) {
        if (error == null) return;
        if (seen.put(error, Boolean.TRUE) != null || getExceptionDetails().size() >= 8) {
            setExceptionTruncated(true);
            return;
        }
        ExceptionDetail detail = new ExceptionDetail();
        detail.setType(error.getClass().getName());
        String message = error.getMessage();
        detail.setMessage(
                message != null && message.length() > 1000 ? message.substring(0, 1000) : message);
        detail.setRelation(relation);
        detail.setParentIndex(parent);
        StackTraceElement[] frames = error.getStackTrace();
        int count = Math.min(frames.length, 40);
        for (int i = 0; i < count; i++)
            detail.getStack().add(StackFrame.fromStackTraceElement(frames[i]));
        detail.setTruncated(frames.length > count || (message != null && message.length() > 1000));
        setExceptionTruncated(isExceptionTruncated() || detail.isTruncated());
        int index = getExceptionDetails().size();
        getExceptionDetails().add(detail);
        captureException(error.getCause(), "cause", index, seen);
        for (Throwable suppressed : error.getSuppressed()) {
            if (getExceptionDetails().size() >= 8) {
                setExceptionTruncated(true);
                break;
            }
            captureException(suppressed, "suppressed", index, seen);
        }
    }
}