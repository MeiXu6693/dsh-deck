package com.meixu6693.dshdeck.harness;

import android.app.Activity;
import android.os.Bundle;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Controlled page for checking that a Harness tool can read the result of a tap. */
public class HarnessScreenProbeActivity extends Activity {
    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(0, (int) (148 * getResources().getDisplayMetrics().density), 0, 0);
        TextView result = new TextView(this);
        result.setText("Harness probe ready");
        Button mark = new Button(this);
        mark.setText("Mark probe");
        mark.setOnClickListener(view -> result.setText("Harness probe marked"));
        page.addView(mark);
        page.addView(result);
        setContentView(page);
    }
}
