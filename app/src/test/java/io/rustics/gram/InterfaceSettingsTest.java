package io.rustics.gram;

import android.app.AlertDialog;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Switch;
import android.widget.TextView;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowAlertDialog;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34, qualifiers="w320dp-h568dp-mdpi")
public class InterfaceSettingsTest {
    public static class OfflineActivity extends MainActivity {
        @Override void connect() {}
    }

    private ActivityController<OfflineActivity> controller;
    private OfflineActivity activity;

    @Before public void start() {
        controller=Robolectric.buildActivity(OfflineActivity.class).setup();
        activity=controller.get();
        AppSettings.preferences(activity).edit().clear().commit();
    }

    @After public void finish() {
        if(controller!=null)controller.pause().stop().destroy();
    }

    private View find(View view,String label) {
        if(view instanceof TextView && label.contentEquals(((TextView)view).getText()))return view;
        if(view instanceof ViewGroup){
            ViewGroup group=(ViewGroup)view;
            for(int i=0;i<group.getChildCount();i++){
                View match=find(group.getChildAt(i),label);
                if(match!=null)return match;
            }
        }
        return null;
    }

    @Test public void accessibilityAndUnreadOptionsAreAvailableInSettings() {
        new AppSettings(activity).show(false);
        AlertDialog dialog=ShadowAlertDialog.getLatestAlertDialog();
        View root=dialog.getWindow().getDecorView();
        assertTrue(find(root,"Уменьшить движение") instanceof Switch);
        assertFalse(((Switch)find(root,"Уменьшить движение")).isChecked());
        assertTrue(find(root,"Повышенная контрастность") instanceof Switch);
        assertFalse(((Switch)find(root,"Повышенная контрастность")).isChecked());
        assertTrue(find(root,"Открывать с первого непрочитанного") instanceof Switch);
        assertTrue(((Switch)find(root,"Открывать с первого непрочитанного")).isChecked());
    }

    @Test public void interfaceScaleChangesDensityWithoutChangingMessageSizeOrSystemFontScale() {
        int originalDensity=activity.getResources().getConfiguration().densityDpi;
        float originalFontScale=activity.getResources().getConfiguration().fontScale;
        AppSettings.preferences(activity).edit().putInt("ui.scale",120).commit();
        controller.pause().stop().destroy();
        controller=Robolectric.buildActivity(OfflineActivity.class).setup();
        activity=controller.get();
        assertEquals(Math.round(originalDensity*1.2f),activity.getResources().getConfiguration().densityDpi);
        assertEquals(originalFontScale,activity.getResources().getConfiguration().fontScale,0.001f);
        assertEquals(16,AppSettings.messageSize(activity));
    }

    @Test public void motionAndUnreadSwitchesPersistWithoutClosingSettings() {
        new AppSettings(activity).show(false);
        AlertDialog dialog=ShadowAlertDialog.getLatestAlertDialog();
        View root=dialog.getWindow().getDecorView();
        ((Switch)find(root,"Уменьшить движение")).performClick();
        ((Switch)find(root,"Открывать с первого непрочитанного")).performClick();
        assertTrue(AppSettings.reduceMotion(activity));
        assertFalse(AppSettings.openUnread(activity));
        assertTrue(dialog.isShowing());
        dialog.dismiss();
        new AppSettings(activity).show(false);
        root=ShadowAlertDialog.getLatestAlertDialog().getWindow().getDecorView();
        assertTrue(((Switch)find(root,"Уменьшить движение")).isChecked());
        assertFalse(((Switch)find(root,"Открывать с первого непрочитанного")).isChecked());
    }

    @Test public void highContrastChangesPaletteAndSurvivesThemeChanges() {
        int normalMuted=activity.ui.muted;
        AppSettings.preferences(activity).edit().putBoolean("accessibility.highContrast",true)
                .putString("theme","dark").commit();
        controller.pause().stop().destroy();
        controller=Robolectric.buildActivity(OfflineActivity.class).setup();
        activity=controller.get();
        assertTrue(activity.ui.dark);
        assertTrue(AppSettings.highContrast(activity));
        int darkMuted=activity.ui.muted;
        AppSettings.preferences(activity).edit().putString("theme","light").commit();
        controller.pause().stop().destroy();
        controller=Robolectric.buildActivity(OfflineActivity.class).setup();
        activity=controller.get();
        assertFalse(activity.ui.dark);
        assertNotEquals(normalMuted,activity.ui.muted);
        assertNotEquals(darkMuted,activity.ui.muted);
        assertTrue(AppSettings.highContrast(activity));
    }
}
