package com.meixu6693.dshdeck.harness;

import android.app.Activity;
import android.content.ClipData;
import android.content.ComponentName;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import java.util.ArrayList;

/** Sends fixed test documents from the test APK's own UID. */
public final class ShareGrantProbeActivity extends Activity {
    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        String key = getIntent().getStringExtra("fixture");
        if (key == null || !key.matches("[a-f0-9]{32}")) {
            finish();
            return;
        }
        Uri first = ShareGrantProbeProvider.uri(getPackageName(), key + "-one");
        Uri second = ShareGrantProbeProvider.uri(getPackageName(), key + "-two");
        String target = getPackageName().substring(0, getPackageName().length() - ".test".length());
        int flags = Intent.FLAG_GRANT_READ_URI_PERMISSION;
        if (getIntent().getBooleanExtra("persist", false)) flags |= Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION;
        if (getIntent().getBooleanExtra("cleanup", false)) {
            revokeUriPermission(target, first, flags);
            revokeUriPermission(target, second, flags);
            ShareGrantProbeProvider.fixture(this, first).delete();
            ShareGrantProbeProvider.fixture(this, second).delete();
            finish();
            return;
        }
        if (getIntent().getBooleanExtra("grantOnly", false)) {
            grantUriPermission(target, first, flags);
            grantUriPermission(target, second, flags);
            finish();
            return;
        }
        Intent share = new Intent(Intent.ACTION_SEND_MULTIPLE);
        share.setComponent(new ComponentName(target, "com.meixu6693.dshdeck.ui.MainActivity"));
        share.setType("application/octet-stream");
        share.putExtra(Intent.EXTRA_TEXT, "Share verification https://example.org/" + key);
        ArrayList<Uri> data = new ArrayList<>();
        data.add(first);
        data.add(second);
        share.putParcelableArrayListExtra(Intent.EXTRA_STREAM, data);
        ClipData clip = ClipData.newRawUri("test documents", first);
        clip.addItem(new ClipData.Item(second));
        share.setClipData(clip);
        share.addFlags(flags);
        startActivity(share);
        finish();
    }
}
