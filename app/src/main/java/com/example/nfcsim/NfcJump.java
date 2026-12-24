package com.example.nfcsim;

import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.nfc.NdefMessage;
import android.nfc.NdefRecord;
import android.nfc.NfcAdapter;

/**
 * 模拟贴标签跳转的核心逻辑，主界面和桌面快捷方式共用。
 *
 * https 链接（如“碰一下”类标签）靠 NDEF_DISCOVERED 意图识别，
 * 直接用浏览器方式打开会静默失败；自定义 scheme 按深链打开。
 * 每种方式失败自动降级到下一种，过程记在 log 里。
 */
public class NfcJump {

    public static final int RESULT_FAIL = 0;
    public static final int RESULT_OK = 1;
    public static final int RESULT_MARKET = 2;

    public static String normalizeLink(String link) {
        if (!link.isEmpty() && !link.contains("://")
                && !link.startsWith("tel:") && !link.startsWith("sms:")
                && !link.startsWith("geo:") && !link.startsWith("mailto:")
                && link.contains(".")) {
            return "https://" + link;
        }
        return link;
    }

    public static int simulate(Context context, String pkgRaw,
                               String linkRaw, StringBuilder log) {
        String pkg = pkgRaw.replaceAll("\\s+", "");
        String link = normalizeLink(linkRaw.replaceAll("\\s+", ""));

        if (pkg.isEmpty() && link.isEmpty()) {
            log.append("包名和链接都是空的。\n");
            return RESULT_FAIL;
        }

        if (link.startsWith("intent://") || link.startsWith("intent:")) {
            try {
                Intent intent = Intent.parseUri(link, Intent.URI_INTENT_SCHEME);
                if (!pkg.isEmpty()) intent.setPackage(pkg);
                if (tryStart(context, intent, log, "解析 intent:// 链接")) {
                    return RESULT_OK;
                }
            } catch (Exception e) {
                log.append("✗ 解析 intent:// 链接失败\n");
            }
        } else if (!link.isEmpty()) {
            Uri uri = Uri.parse(link);
            String scheme = uri.getScheme();
            boolean isWebLink = "http".equalsIgnoreCase(scheme)
                    || "https".equalsIgnoreCase(scheme);

            if (!pkg.isEmpty() && isWebLink) {
                if (tryStart(context, buildNdefIntent(pkg, uri), log,
                        "NDEF 模拟贴标签 -> " + pkg)) {
                    return RESULT_OK;
                }
                if (tryStart(context, viewIntent(uri).setPackage(pkg), log,
                        "指定应用打开链接 -> " + pkg)) {
                    return RESULT_OK;
                }
            } else if (!pkg.isEmpty()) {
                if (tryStart(context, viewIntent(uri).setPackage(pkg), log,
                        "指定应用打开链接 -> " + pkg)) {
                    return RESULT_OK;
                }
                if (tryStart(context, buildNdefIntent(pkg, uri), log,
                        "NDEF 模拟贴标签 -> " + pkg)) {
                    return RESULT_OK;
                }
            }
            if (isWebLink && pkg.isEmpty()) {
                log.append("提示：https 链接没填包名时只能按普通链接打开，"
                        + "“碰一下”这类标签需要填包名才能模拟贴标签。\n");
            }
            if (tryStart(context, viewIntent(uri), log, "系统打开链接")) {
                return RESULT_OK;
            }
        }

        if (!pkg.isEmpty()) {
            Intent launch = context.getPackageManager()
                    .getLaunchIntentForPackage(pkg);
            if (launch != null
                    && tryStart(context, launch, log, "按包名打开应用")) {
                return RESULT_OK;
            }
            if (tryStart(context,
                    viewIntent(Uri.parse("market://details?id=" + pkg)),
                    log, "打开应用商店")) {
                return RESULT_MARKET;
            }
        }
        return RESULT_FAIL;
    }

    /** 构造和真贴 NFC 标签时系统分发的一样的意图。 */
    private static Intent buildNdefIntent(String pkg, Uri uri) {
        NdefMessage message;
        try {
            NdefRecord uriRecord = NdefRecord.createUri(uri);
            NdefRecord aarRecord = NdefRecord.createApplicationRecord(pkg);
            message = new NdefMessage(
                    new NdefRecord[]{uriRecord, aarRecord});
        } catch (IllegalArgumentException e) {
            return null;
        }
        Intent intent = new Intent(NfcAdapter.ACTION_NDEF_DISCOVERED);
        intent.setPackage(pkg);
        intent.setData(uri);
        intent.addCategory(Intent.CATEGORY_DEFAULT);
        intent.putExtra(NfcAdapter.EXTRA_NDEF_MESSAGES,
                new NdefMessage[]{message});
        return intent;
    }

    private static Intent viewIntent(Uri uri) {
        // 不要加 CATEGORY_BROWSABLE：有些应用的 scheme 入口没声明这个类别，
        // 加了反而匹配不到，导致深链打不开。
        Intent intent = new Intent(Intent.ACTION_VIEW, uri);
        intent.addCategory(Intent.CATEGORY_DEFAULT);
        return intent;
    }

    private static boolean tryStart(Context context, Intent intent,
                                    StringBuilder log, String what) {
        if (intent == null) {
            log.append("✗ ").append(what).append("（链接格式不合法）\n");
            return false;
        }
        try {
            context.startActivity(intent);
            log.append("✓ ").append(what).append("\n");
            return true;
        } catch (ActivityNotFoundException | SecurityException e) {
            log.append("✗ ").append(what)
                    .append("（").append(e.getClass().getSimpleName())
                    .append("）\n");
            return false;
        }
    }
}
