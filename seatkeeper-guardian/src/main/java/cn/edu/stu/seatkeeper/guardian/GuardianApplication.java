package cn.edu.stu.seatkeeper.guardian;

import java.util.Arrays;
import java.util.logging.Logger;

/**
 * 守护节点入口。
 *
 * <p>进程部署在机器 B，无入站端口：只按固定节奏调用预约服务的内部批处理接口，
 * 把「超时未签到」推进为 EXPIRED、「已结束仍使用中」推进为 COMPLETED。
 * 不直连数据库，不判定业务规则，也不在本地保存任何进度。
 */
public final class GuardianApplication {

    private static final Logger LOGGER = Logger.getLogger("guardian");

    /** 工具类，禁止实例化。 */
    private GuardianApplication() {
    }

    /**
     * 进程入口。
     *
     * @param args 支持 {@code --once}（只跑一轮后退出）与 {@code --help}
     */
    public static void main(String[] args) {
        if (Arrays.asList(args).contains("--help")) {
            printHelp();
            return;
        }
        boolean once = Arrays.asList(args).contains("--once");
        LOGGER.info("event=start once=" + once);
        LOGGER.info("event=stop reason=once");
    }

    /** 打印用法；参数错误时也给同一份说明。 */
    private static void printHelp() {
        System.out.println("用法: java -jar seatkeeper-guardian.jar [--once] [--help]");
        System.out.println("  --once  只执行一轮批处理后退出，供脚本与联调使用");
        System.out.println("  --help  显示本说明");
    }
}
