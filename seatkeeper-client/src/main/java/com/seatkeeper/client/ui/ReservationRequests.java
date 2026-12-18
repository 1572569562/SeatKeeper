package com.seatkeeper.client.ui;

/**
 * 只在 JavaFX 线程调用。慢查询期间的多次刷新合并成一次；
 * 签到、取消开始时丢弃已经发出的查询，操作结束后再读最新状态。
 */
final class ReservationRequests {
    private boolean loading;
    private boolean queued;
    private boolean stale;
    private boolean acting;
    private boolean disposed;

    boolean beginRefresh() {
        if (disposed || acting) {
            return false;
        }
        if (loading) {
            queued = true;
            return false;
        }
        loading = true;
        queued = false;
        stale = false;
        return true;
    }

    /** 是否仍可将本次查询结果渲染到面板。 */
    boolean endRefresh() {
        loading = false;
        return !disposed && !stale;
    }

    boolean needsRefresh() {
        return queued && !disposed && !acting;
    }

    boolean beginAction() {
        if (disposed || acting) {
            return false;
        }
        acting = true;
        stale = true;
        return true;
    }

    boolean endAction() {
        acting = false;
        return !disposed;
    }

    void dispose() {
        disposed = true;
    }
}
