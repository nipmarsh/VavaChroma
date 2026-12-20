package org.chroma.vavamenu;

import android.app.Activity;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.os.Bundle;

/** Behind each tile (HDMI 1, AV, Help...): opens its target and closes. */
public class ToolActivity extends Activity {
    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        try {
            ActivityInfo ai = getPackageManager().getActivityInfo(getComponentName(), PackageManager.GET_META_DATA);
            if (ai.metaData != null) Tools.open(this, ai.metaData.getString("tool", ""));
        } catch (PackageManager.NameNotFoundException ignored) {
        }
        finish();
    }
}
