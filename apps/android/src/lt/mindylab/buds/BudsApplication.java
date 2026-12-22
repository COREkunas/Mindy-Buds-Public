package lt.mindylab.buds;

import android.app.Application;

/** Apply the saved language before activities, overlay or recording services start. */
public final class BudsApplication extends Application {
    @Override public void onCreate(){
        super.onCreate();
        AppText.androidLanguage(getSharedPreferences("ui",MODE_PRIVATE).getString("language","en"));
    }
}
