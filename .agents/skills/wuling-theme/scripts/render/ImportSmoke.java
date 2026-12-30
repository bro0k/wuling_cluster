package local;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, manifest = Config.NONE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@SuppressWarnings("deprecation")
public class ImportSmoke {
    @Test
    public void check() throws Exception {
        // Config.NONE has a synthetic version of zero. Model the same version
        // check as the actual APK whose rendering resources we load.
        var app = RuntimeEnvironment.getApplication();
        var pm = app.getPackageManager();
        var info = pm.getPackageInfo(app.getPackageName(), 0);
        info.setLongVersionCode(Long.parseLong(System.getProperty("appVersionCode")));
        org.robolectric.shadows.ShadowPackageManager shadow = org.robolectric.shadow.api.Shadow.extract(pm);
        shadow.installPackage(info);
        Verify.INSTANCE.verify(app);
    }
}
