package com.seatkeeper.client;

/** jpackage 的非模块化启动入口，交由 JavaFX Application 自行初始化运行时。 */
public final class Launcher {
    private Launcher() {
    }

    public static void main(String[] args) {
        SeatKeeperApp.main(args);
    }
}
