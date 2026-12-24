import com.android.apksig.*;
import java.io.*;
import java.security.*;
import java.security.cert.X509Certificate;
import java.util.List;

/** Signs an APK and checks the result. The key's password comes from FRAME_KEY_PASSWORD. */
public class Sign {
    public static void main(String[] a) throws Exception {
        KeyStore ks = KeyStore.getInstance("PKCS12");
        char[] pw = System.getenv("FRAME_KEY_PASSWORD").toCharArray();
        try (InputStream in = new FileInputStream(a[0])) { ks.load(in, pw); }
        String alias = ks.aliases().nextElement();
        var signer = new ApkSigner.SignerConfig.Builder("frame", (PrivateKey) ks.getKey(alias, pw), List.of((X509Certificate) ks.getCertificate(alias))).build();
        new ApkSigner.Builder(List.of(signer)).setInputApk(new File(a[1])).setOutputApk(new File(a[2])).setMinSdkVersion(34).setAlignFileSize(true).build().sign();
        var r = new ApkVerifier.Builder(new File(a[2])).setMinCheckedPlatformVersion(34).build().verify();
        System.out.println("signature verified: " + r.isVerified() + " " + r.getErrors());
        if (!r.isVerified()) System.exit(1);
    }
}
