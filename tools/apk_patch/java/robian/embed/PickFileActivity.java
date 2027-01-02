package robian.embed;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.util.Log;
import android.webkit.ValueCallback;

/**
 * Lets the player choose a file for the in-game menu, whose process has no other activity. Nothing
 * of it is seen: it opens the phone's file picker and goes. EmbeddedMenu calls pick() by its name.
 */
public final class PickFileActivity extends Activity {
    private static final class Request {
        final Intent picker;
        final ValueCallback<Uri> done;

        Request(Intent picker, ValueCallback<Uri> done) {
            this.picker = picker;
            this.done = done;
        }
    }

    // Not in the intent: a callback cannot be. If Android ends the process meanwhile, nothing is
    // left to call either.
    private static Request request;

    private Request asked;

    /**
     * Opens picker. done gets the file, or null when the phone has no picker; it is not called if
     * none is chosen.
     */
    public static void pick(Context context, Intent picker, ValueCallback<Uri> done) {
        request = new Request(picker, done);
        context.startActivity(
                new Intent(context, PickFileActivity.class)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
    }

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        asked = request;
        // Made again as the screen turned under the picker, whose answer still comes.
        if (state != null) return;
        if (asked == null) {
            finish();
            return;
        }
        try {
            startActivityForResult(asked.picker, 1);
        } catch (ActivityNotFoundException error) {
            Log.w(Engine.TAG, "The phone has no file picker", error);
            asked.done.onReceiveValue(null);
            finish();
        }
    }

    @Override
    protected void onActivityResult(int code, int result, Intent data) {
        super.onActivityResult(code, result, data);
        Uri file = result == RESULT_OK && data != null ? data.getData() : null;
        if (file != null && asked != null) asked.done.onReceiveValue(file);
        finish();
    }

    @Override
    protected void onDestroy() {
        // One left open may go after the next was asked for.
        if (isFinishing() && request == asked) request = null;
        super.onDestroy();
    }
}
