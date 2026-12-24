package com.example.nfcsim;

import android.app.Activity;
import android.os.Bundle;
import android.widget.Toast;

/**
 * 桌面快捷方式的入口：点桌面图标直接模拟跳转，不打开主界面。
 * 快捷方式里存了名称、包名和链接，删掉主界面的常用条目不影响它。
 */
public class ShortcutActivity extends Activity {

    public static final String EXTRA_NAME = "name";
    public static final String EXTRA_PKG = "pkg";
    public static final String EXTRA_LINK = "link";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        String name = getIntent().getStringExtra(EXTRA_NAME);
        String pkg = getIntent().getStringExtra(EXTRA_PKG);
        String link = getIntent().getStringExtra(EXTRA_LINK);
        if (pkg == null) pkg = "";
        if (link == null) link = "";

        StringBuilder log = new StringBuilder();
        int result = NfcJump.simulate(this, pkg, link, log);
        if (result == NfcJump.RESULT_OK) {
            Profiles.recordUse(this, pkg, NfcJump.normalizeLink(link));
        } else if (result == NfcJump.RESULT_MARKET) {
            Toast.makeText(this, "该应用未安装，已打开应用商店",
                    Toast.LENGTH_SHORT).show();
        } else {
            Toast.makeText(this, "跳转失败："
                    + (name != null ? name : pkg), Toast.LENGTH_LONG).show();
        }
        finish();
    }
}
