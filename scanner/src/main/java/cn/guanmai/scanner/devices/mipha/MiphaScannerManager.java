package cn.guanmai.scanner.devices.mipha;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.support.annotation.NonNull;
import android.text.TextUtils;
import android.util.Log;
import android.view.KeyEvent;

import java.lang.ref.WeakReference;
import java.util.List;

import cn.guanmai.scanner.IScannerManager;
import cn.guanmai.scanner.LogUtil;
import cn.guanmai.scanner.SupporterManager;

/**
 * mipha 扫码方案适配（kte 协议，与 KP18 同源）。
 *
 * <p>用于 MTK 交钥匙方案、厂牌标识为 "alps" 但扫码服务实为 mipha 的 PDA（如 SmartPDA, Android 14）。
 * 此类机器预装 com.mipha.ScanDemo（系统级应用，内含 com.mipha.sdkservice.service.ScanService），
 * 没有智联天地(zltd)的扫码服务——若按厂牌 "alps" 走 {@link cn.guanmai.scanner.AlpsScannerManager}
 * 会因 SDK 内服务为 null 而闪退，因此匹配时需先探测 mipha 服务再分流到本类。
 *
 * <p>对接走纯广播，不依赖厂商 SDK：
 * <ul>
 *   <li>收码广播：action = {@code com.kte.scan.result}，extra {@code code} 为码值字符串
 *       （{@code type} 码制 / {@code code_src} 原始字节，见供应商文档《SDK获取条码扫描结果v1.0》）</li>
 *   <li>配置广播：action = {@code com.android.scanner.service_settings}，
 *       extra {@code barcode_send_mode}={@code BROADCAST} 强制广播输出
 *       （该机型出厂默认 FOCUS 填充输入框，不切广播收不到码）</li>
 *   <li>扫码头开关：action = {@code com.android.scanner.enabled}，
 *       extra {@code scanCmd}={@code enabled}/{@code disabled}</li>
 *   <li>程序触发扫码：广播 {@code android.intent.action.SCAN_KEY.down}（模拟按下扫码键）</li>
 * </ul>
 *
 * <p>Android 13+ 运行时注册跨进程广播接收器必须显式声明导出标志，
 * 扫码结果由 mipha 扫描服务跨进程广播发出，故用 RECEIVER_EXPORTED（参考 T1S 的修复），
 * 另用 try/catch 兜底保证注册失败也不闪退。
 */
public class MiphaScannerManager implements IScannerManager {
    private static final String TAG = "MiphaScanner";

    /** mipha 扫码服务所在的系统预装应用包名（用于服务存在性探测） */
    public static final String MIPHA_PACKAGE = "com.mipha.ScanDemo";
    /** mipha 扫码服务 action（用于服务存在性探测，与官方绑定 Intent 一致） */
    public static final String MIPHA_SERVICE_ACTION = "com.mipha.sdkservice.service.ScanService";
    /** mipha 扫码服务组件类名（用于显式拉起常驻服务） */
    private static final String MIPHA_SERVICE_CLASS = "com.mipha.sdkservice.service.ScanService";
    /**
     * 联发科 DuraSpeed (SuppressAction) 内置放行的 Service Action。
     * 显式指定 ComponentName 时系统仅按组件名路由，但 ActiveServices.bringUpServiceLocked 会将 Action 透传给 DuraSpeed；
     * 携带此 Action 既可直接静默放行拉起 ScanService（无需跳界面），又会触发 DuraSpeed 将 com.mipha.ScanDemo
     * 移出 suppress list，避免其后续发出的 com.kte.scan.result 扫码广播被系统静默拦截。
     */
    private static final String DURASPEED_EXEMPT_SERVICE_ACTION = "android.view.InputMethod";
    /** mipha 轻量导出页（用于极端情况下后台拉起仍抛 SecurityException 时的二级兜底唤醒） */
    private static final String MIPHA_WAKE_ACTIVITY_CLASS = "com.mipha.ScanDemo.VersionInfoActivity";
    /**
     * ScanService 冷启动初始化 miphahal（约 2.6~3s）+ ScanHandler 内置 Thread.sleep(2000) 合计约 5s 后，
     * 才会动态注册 com.android.scanner.service_settings 接收器；分段延迟补发以覆盖冷启动及高负载慢启动窗口。
     */
    private static final long[] INIT_SETTING_RETRY_DELAYS_MS = new long[]{3500L, 6500L, 9500L};

    /** 扫码结果广播 action（kte 协议默认值，与 KP18 相同） */
    private static final String ACTION_DATA_CODE_RECEIVED = "com.kte.scan.result";
    /** 扫码服务设置广播 action */
    private static final String ACTION_SCANNER_SETTING = "com.android.scanner.service_settings";
    /** 扫码头启用/禁用广播 action */
    private static final String ACTION_SCANNER_ENABLE = "com.android.scanner.enabled";
    /** 扫码结果 extra key：码值字符串 */
    private static final String SCAN_RESULT = "code";
    /** 模拟扫码键按下（触发一次扫码） */
    private static final String ACTION_SCAN_KEY_DOWN = "android.intent.action.SCAN_KEY.down";

    private Handler handler = new Handler(Looper.getMainLooper());
    private Context mContext;
    private WeakReference<Activity> mHostActivityRef;
    private static MiphaScannerManager instance;
    private SupporterManager.IScanListener listener;

    /**
     * 探测当前设备是否为 mipha 扫码方案（预装的 mipha 扫码服务是否可解析）。
     * 用于 "alps" 厂牌撞名机型与真正的智联天地机型分流。
     */
    public static boolean hasMiphaScannerService(Context context) {
        try {
            Intent intent = new Intent();
            intent.setPackage(MIPHA_PACKAGE);
            intent.setAction(MIPHA_SERVICE_ACTION);
            List<android.content.pm.ResolveInfo> services =
                    context.getPackageManager().queryIntentServices(intent, 0);
            return services != null && !services.isEmpty();
        } catch (Exception e) {
            Log.e(TAG, "hasMiphaScannerService failed", e);
            return false;
        }
    }

    private BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, final Intent intent) {
            if (intent == null) {
                return;
            }
            handler.post(new Runnable() {
                @Override
                public void run() {
                    String result = intent.getStringExtra(SCAN_RESULT);
                    LogUtil.printLog("[RECV] data=" + result);
                    if (!TextUtils.isEmpty(result) && listener != null) {
                        listener.onScannerResultChange(result);
                    }
                }
            });
        }
    };

    private MiphaScannerManager(Context activity) {
        updateContext(activity);
    }

    private void updateContext(Context context) {
        if (context == null) {
            return;
        }
        Context appContext = context.getApplicationContext();
        this.mContext = appContext != null ? appContext : context;
        if (context instanceof Activity) {
            this.mHostActivityRef = new WeakReference<>((Activity) context);
        }
    }

    public static MiphaScannerManager getInstance(Context activity) {
        if (instance == null) {
            synchronized (MiphaScannerManager.class) {
                if (instance == null) {
                    instance = new MiphaScannerManager(activity);
                }
            }
        } else {
            instance.updateContext(activity);
        }
        return instance;
    }

    private final Runnable initSettingRetryRunnable = new Runnable() {
        @Override
        public void run() {
            initSetting();
        }
    };

    @Override
    public void init() {
        startScanToolService();
        initSetting();
        scheduleInitSettingRetries();
        registerReceiver();
        if (listener != null) {
            listener.onScannerServiceConnected();
        }
    }

    /**
     * 显式拉起预装 com.mipha.ScanDemo 的 ScanService。
     *
     * <p>背景：该机型固件中 ScanDemo 的开机广播 Action 注册有误（android.kte.intent.action.BOOT_COMPLETED），
     * 且新机恢复出厂或被强行停止后处于 stopped=true 状态，若未手动打开过 ScanDemo，后台 ScanService 不会运行，
     * 导致激光头未上电（setPowerMode(1) 未执行）、按物理扫码键不亮灯。
     * 优先直接 startForegroundService 静默拉起；若命中联发科 DuraSpeed 对 stopped 应用的后台启动拦截（SecurityException），
     * 则自动回退为短暂唤起 ScanDemo 的导出 Activity 解除拦截并立即无动画切回当前界面。
     */
    private void startScanToolService() {
        try {
            startServiceDirect();
        } catch (SecurityException se) {
            Log.w(TAG, "后台直接拉起 mipha ScanService 被系统拦截，回退 Activity 唤醒", se);
            wakeUpStoppedPackageViaActivity();
        } catch (Exception e) {
            Log.e(TAG, "拉起 mipha ScanService 失败", e);
        }
    }

    private void startServiceDirect() {
        Intent intent = new Intent(DURASPEED_EXEMPT_SERVICE_ACTION);
        intent.setComponent(new ComponentName(MIPHA_PACKAGE, MIPHA_SERVICE_CLASS));
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            mContext.startForegroundService(intent);
        } else {
            mContext.startService(intent);
        }
    }

    private void wakeUpStoppedPackageViaActivity() {
        final Activity hostActivity = mHostActivityRef != null ? mHostActivityRef.get() : null;
        if (hostActivity == null || hostActivity.isFinishing()) {
            Log.w(TAG, "hostActivity 不可用，跳过 Activity 唤醒兜底");
            return;
        }
        handler.post(new Runnable() {
            @Override
            public void run() {
                if (hostActivity.isFinishing()) {
                    return;
                }
                try {
                    Intent wakeIntent = new Intent();
                    wakeIntent.setComponent(new ComponentName(MIPHA_PACKAGE, MIPHA_WAKE_ACTIVITY_CLASS));
                    wakeIntent.addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION);
                    hostActivity.startActivity(wakeIntent);
                    Log.i(TAG, "已唤起 VersionInfoActivity 解除 mipha stopped 状态");

                    handler.postDelayed(new Runnable() {
                        @Override
                        public void run() {
                            try {
                                if (!hostActivity.isFinishing()) {
                                    Intent returnIntent = new Intent(hostActivity, hostActivity.getClass());
                                    returnIntent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP
                                            | Intent.FLAG_ACTIVITY_SINGLE_TOP
                                            | Intent.FLAG_ACTIVITY_NO_ANIMATION);
                                    hostActivity.startActivity(returnIntent);
                                }
                            } catch (Exception e) {
                                Log.w(TAG, "切回宿主 Activity 失败", e);
                            }
                            try {
                                startServiceDirect();
                            } catch (Exception e) {
                                Log.w(TAG, "唤醒后补拉 ScanService 失败", e);
                            }
                        }
                    }, 600L);
                } catch (Exception e) {
                    Log.e(TAG, "通过 Activity 唤醒 mipha ScanService 失败", e);
                }
            }
        });
    }

    private void scheduleInitSettingRetries() {
        handler.removeCallbacks(initSettingRetryRunnable);
        for (long delayMs : INIT_SETTING_RETRY_DELAYS_MS) {
            handler.postDelayed(initSettingRetryRunnable, delayMs);
        }
    }

    /** 强制把扫码服务输出设为广播模式（kte 协议 action/key 为固定值），不依赖设备预配置 */
    private void initSetting() {
        try {
            Intent intent = new Intent(ACTION_SCANNER_SETTING);
            intent.putExtra("barcode_send_mode", "BROADCAST");
            mContext.sendBroadcast(intent);
        } catch (Exception e) {
            Log.w(TAG, "initSetting failed", e);
        }
    }

    private void registerReceiver() {
        try {
            IntentFilter intentFilter = new IntentFilter();
            intentFilter.addAction(ACTION_DATA_CODE_RECEIVED);
            if (Build.VERSION.SDK_INT >= 34) {
                // Android 14：必须显式声明导出标志，否则 SecurityException 闪退；
                // 扫码结果来自 mipha 扫描服务（跨进程），故用 RECEIVER_EXPORTED。
                // 用字面量 0x2（=Context.RECEIVER_EXPORTED）：本库 compileSdk=28，该常量在 API 28 的 android.jar 中不存在。
                mContext.registerReceiver(receiver, intentFilter, 0x2);
            } else {
                mContext.registerReceiver(receiver, intentFilter);
            }
        } catch (Exception e) {
            // 兜底：保证不会因为注册广播而闪退；若走到这里，扫码会失效，需结合日志排查。
            Log.e(TAG, "registerReceiver failed", e);
            if (listener != null) {
                listener.onScannerInitFail();
            }
        }
    }

    @Override
    public void recycle() {
        handler.removeCallbacks(initSettingRetryRunnable);
        try {
            mContext.unregisterReceiver(receiver);
        } catch (Exception e) {
            Log.w(TAG, "unregister receiver failed", e);
        }
    }

    @Override
    public void setScannerListener(@NonNull SupporterManager.IScanListener listener) {
        this.listener = listener;
    }

    @Override
    public void sendKeyEvent(KeyEvent key) {
        LogUtil.printLog("[sendKeyEvent] value=" + key);
    }

    @Override
    public int getScannerModel() {
        LogUtil.printLog("[getScannerModel] value=" + 0);
        return 0;
    }

    @Override
    public void scannerEnable(boolean enable) {
        try {
            Intent intent = new Intent(ACTION_SCANNER_ENABLE);
            intent.putExtra("scanCmd", enable ? "enabled" : "disabled");
            mContext.sendBroadcast(intent);
        } catch (Exception e) {
            Log.w(TAG, "scannerEnable failed, enable=" + enable, e);
        }
    }

    @Override
    public void setScanMode(String mode) {
        LogUtil.printLog("[setScanMode] value=" + mode);
    }

    @Override
    public void setDataTransferType(String type) {
        LogUtil.printLog("[setDataTransferType] value=" + type);
    }

    @Override
    public void singleScan(boolean bool) {
        if (bool) {
            // 程序触发单次扫码：模拟扫码键按下（物理按键由扫码服务自行处理，无需此调用）
            try {
                mContext.sendBroadcast(new Intent(ACTION_SCAN_KEY_DOWN));
            } catch (Exception e) {
                Log.w(TAG, "singleScan failed", e);
            }
        }
    }

    @Override
    public void continuousScan(boolean bool) {
        LogUtil.printLog("[continuousScan] value=" + bool);
    }
}
