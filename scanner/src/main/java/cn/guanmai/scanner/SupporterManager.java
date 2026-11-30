package cn.guanmai.scanner;

import android.content.Context;
import android.os.Build;
import android.support.annotation.NonNull;
import android.util.Log;
import android.view.KeyEvent;

import cn.guanmai.scanner.devices.HandHeld.HandHeldScannerManager;
import cn.guanmai.scanner.devices.ct58.CT58ScannerManager;
import cn.guanmai.scanner.devices.jb.HT380KScannerManager;
import cn.guanmai.scanner.devices.kp18.KP18ScannerManager;
import cn.guanmai.scanner.devices.mipha.MiphaScannerManager;
import cn.guanmai.scanner.devices.newland.MT6210ScannerManager;
import cn.guanmai.scanner.devices.pda.PDAScannerManager;
import cn.guanmai.scanner.devices.seuic.AutoId3PScannerManager;
import cn.guanmai.scanner.devices.seuic.PDT90FScannerManager;
import cn.guanmai.scanner.devices.sg6900.SG6900ScannerManager;

public class SupporterManager<T extends IScannerManager> {
    private static SupporterManager<IScannerManager> instance;
    private T scannerManager;

    /**
     * SUNMI: 商米科技 L2 手持扫码设备
     * ALPS: 智联天地的扫码 PDA, 型号 N2S000
     * MIPHA: mipha 扫码方案(kte 广播协议,同 KP18)。MTK 交钥匙方案的 PDA 厂牌标识多为 "alps"，
     *        其中部分新机型(如 SmartPDA, Android 14)扫码服务实为 mipha、并无 zltd 服务，
     *        仅凭厂牌会误匹配 alps 而闪退，因此命中 alps 时需探测 mipha 服务再分流
     * SEUIC: 东大集成
     * UBX: 优博讯
     * 型号SG6900: 深圳市思感科技有限公司
     * 型号HT380K: 深圳市捷宝科技有限公司
     * 型号 NLS-MT6210，制造商 Newland
     * 型号 NLS-MT9210，制造商 Newland
     * 型号 GM-B9920P，制造商Hand-held Terminal
     */
    public enum ScannerSupporter {
        alps("alps"),
        CT58("CT58"),
        HAND_HELD("GM-B9920P"), HT380K("HT380K"),
        idata("idata"),
        KP18("KP18"),
        MT90("NLS-MT90"), MT66("NLS-MT66"), MT6210("NLS-MT6210"), MT9210("NLS-MT9210"),
        MIPHA("mipha"),
        OTHER("OTHER"),
        PDA("PDA"), PDT90F("PDT-90F"), AUTOID3P("AUTOID 3P"),
        SG6900("SG6900"), SUNMI("SUNMI"), SEUIC("SEUIC"),
        T1("T1"),
        T1S("T1S"),
        UBX("UBX");

        private String name;

        ScannerSupporter(String name) {
            this.name = name;
        }

        public String getName() {
            return name;
        }

        public void setName(String name) {
            this.name = name;
        }
    }

    private ScannerSupporter getSupporter() {
        Log.e("TAG", "型号" + Build.MODEL + "，厂商" + Build.MANUFACTURER);
        // 先根据型号适配
        for (ScannerSupporter supporter : ScannerSupporter.values()) {
            if (supporter.getName().equals(Build.MODEL)) {
                return supporter;
            }
        }
        // 型号没有，再尝试根据厂商适配
        for (ScannerSupporter supporter : ScannerSupporter.values()) {
            if (supporter.getName().equals(Build.MANUFACTURER)) {
                return supporter;
            }
        }
        return ScannerSupporter.OTHER;
    }

    public SupporterManager(Context context, @NonNull IScanListener listener) {
        ScannerSupporter scannerSupporter = getSupporter();
        if (scannerSupporter == ScannerSupporter.alps
                && MiphaScannerManager.hasMiphaScannerService(context)) {
            // "alps" 是 MTK 方案的默认厂牌标识，会撞名：探测到 mipha 扫码服务说明
            // 该机并非智联天地机型，走 mipha 适配，避免 zltd 服务缺失导致闪退。
            scannerSupporter = ScannerSupporter.MIPHA;
        }
        Log.i("Scanner","[ScannerSupporter] ="+scannerSupporter);
        switch (scannerSupporter) {
            case SUNMI:
                scannerManager = (T) SunmiScannerManager.getInstance(context);
                break;
            case alps:
                scannerManager = (T) AlpsScannerManager.getInstance(context);
                break;
            case MIPHA:
                scannerManager = (T) MiphaScannerManager.getInstance(context);
                break;
            case SEUIC:
                scannerManager = (T) SEUICScannerManager.getInstance(context);
                break;
            case MT6210:
            case MT9210:
            case MT90:
            case MT66:
                scannerManager = (T) MT6210ScannerManager.getInstance(context);
                break;
            case UBX:
                scannerManager = (T) UBXScannerManager.getInstance(context);
                break;
            case idata:
            case T1:
                scannerManager = (T) IDataScannerManager.getInstance(context);
                break;
            case T1S:
                scannerManager = (T) IDataT1SScannerManager.getInstance(context);
                break;
            case SG6900:
                scannerManager = (T) SG6900ScannerManager.getInstance(context);
                break;
            case HT380K:
                scannerManager = (T) HT380KScannerManager.getInstance(context);
                break;
            case PDA:
                scannerManager = (T) PDAScannerManager.getInstance(context);
                break;
            case PDT90F:
                scannerManager = (T) PDT90FScannerManager.getInstance(context);
                break;
            case AUTOID3P:
                scannerManager = (T) AutoId3PScannerManager.getInstance(context);
                break;
            case CT58:
                scannerManager = (T) CT58ScannerManager.getInstance(context);
                break;
            case HAND_HELD:
                scannerManager = (T) HandHeldScannerManager.getInstance(context);
                break;
            case KP18:
                scannerManager = (T) KP18ScannerManager.getInstance(context);
                break;
            default:
                scannerManager = (T) new OtherScannerManager(context);
                break;
        }

        Log.i("Scanner","[scannerManager] ="+scannerManager);
        scannerManager.setScannerListener(listener);
        scannerManager.init();
    }

    public void recycle() {
        scannerManager.recycle();
    }

    public void setScannerListener(@NonNull IScanListener listener) {
        scannerManager.setScannerListener(listener);
    }

    public void sendKeyEvent(KeyEvent key) {
        scannerManager.sendKeyEvent(key);
    }

    public int getScannerModel() {
        return scannerManager.getScannerModel();
    }

    public void scannerEnable(Boolean enable) {
        scannerManager.scannerEnable(enable);
    }

    public void setScanMode(String mode) {
        scannerManager.setScanMode(mode);
    }

    public void setDataTransferType(String type) {
        scannerManager.setDataTransferType(type);
    }

    public void singleScan(Boolean bool) {
        scannerManager.singleScan(bool);
    }

    public void continuousScan(Boolean bool) {
        scannerManager.continuousScan(bool);
    }

    public interface IScanListener {
        void onScannerResultChange(String result);

        void onScannerServiceConnected();

        void onScannerServiceDisconnected();

        void onScannerInitFail();
    }
}
