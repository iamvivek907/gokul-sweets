package in.gokulsweets.mobile.core;

import android.app.Activity;
import android.graphics.Color;
import android.os.Bundle;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Shows the app identity and verifies the shared DEV connection during scaffold testing. */
public abstract class EnvironmentActivity extends Activity {
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private TextView status;
    private Button check;

    /** Builds the launch screen and keeps its controls clear of system bars and display cutouts. */
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        ScrollView scroll = new ScrollView(this);
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        int padding = Math.round(24 * getResources().getDisplayMetrics().density);
        content.setPadding(padding, padding, padding, padding);
        scroll.setOnApplyWindowInsetsListener(
                (view, insets) -> {
                    if (android.os.Build.VERSION.SDK_INT >= 30) {
                        android.graphics.Insets safeArea = insets.getInsets(
                                WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                        view.setPadding(safeArea.left, safeArea.top, safeArea.right, safeArea.bottom);
                    }
                    return insets;
                });

        TextView heading = new TextView(this);
        heading.setText(getApplicationInfo().labelRes);
        heading.setTextSize(28);
        heading.setTextColor(Color.rgb(36, 23, 21));
        if (android.os.Build.VERSION.SDK_INT >= 28) {
            heading.setAccessibilityHeading(true);
        }
        content.addView(heading);

        TextView environment = new TextView(this);
        environment.setText(R.string.environment_dev);
        content.addView(environment);

        status = new TextView(this);
        status.setText(R.string.environment_status);
        status.setAccessibilityLiveRegion(TextView.ACCESSIBILITY_LIVE_REGION_POLITE);
        content.addView(status);

        check = new Button(this);
        check.setText(R.string.environment_check);
        check.setOnClickListener(view -> checkConnection());
        content.addView(check);

        scroll.addView(content);
        setContentView(scroll);
    }

    /** Runs the bounded probe off the UI thread and publishes its result while this screen exists. */
    private void checkConnection() {
        check.setEnabled(false);
        status.setText(R.string.environment_checking);
        worker.execute(
                () -> {
                    boolean available = EnvironmentProbe.isAvailable();
                    runOnUiThread(
                            () -> {
                                if (isDestroyed()) {
                                    return;
                                }
                                status.setText(
                                        available
                                                ? R.string.environment_connected
                                                : R.string.environment_unavailable);
                                check.setEnabled(true);
                            });
                });
    }

    /** Releases the screen's worker and prevents pending work from updating a destroyed screen. */
    @Override
    protected void onDestroy() {
        worker.shutdownNow();
        super.onDestroy();
    }
}
