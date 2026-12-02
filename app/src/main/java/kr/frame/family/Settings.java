package kr.frame.family;

import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import javax.crypto.*;
import javax.crypto.spec.GCMParameterSpec;
import java.security.*;
import org.json.JSONObject;

final class Settings {
    private static final String ALIAS="family.frame.album.v1";
    private final SharedPreferences prefs;
    Settings(SharedPreferences prefs){this.prefs=prefs;}
    private SecretKey key() throws Exception {
        KeyStore ks=KeyStore.getInstance("AndroidKeyStore");ks.load(null);
        if (ks.containsAlias(ALIAS)) return (SecretKey)ks.getKey(ALIAS,null);
        KeyGenerator gen=KeyGenerator.getInstance("AES","AndroidKeyStore");
        gen.init(new KeyGenParameterSpec.Builder(ALIAS,KeyProperties.PURPOSE_ENCRYPT|KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build());
        return gen.generateKey();
    }
    synchronized JSONObject load() throws Exception {
        String value=prefs.getString("album",null);
        if(value==null) return null;
        String[] parts=value.split("\\.",2);Cipher c=Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.DECRYPT_MODE,key(),new GCMParameterSpec(128,Base64.decode(parts[0],Base64.NO_WRAP)));
        return new JSONObject(new String(c.doFinal(Base64.decode(parts[1],Base64.NO_WRAP)),"UTF-8"));
    }
    synchronized void save(String link,String pass,String certificateHost) throws Exception {
        Cipher c=Cipher.getInstance("AES/GCM/NoPadding");c.init(Cipher.ENCRYPT_MODE,key());
        String payload=new JSONObject().put("link",link).put("password",pass).put("certificateHost",certificateHost).toString();
        String val=Base64.encodeToString(c.getIV(),Base64.NO_WRAP)+"."+Base64.encodeToString(c.doFinal(payload.getBytes("UTF-8")),Base64.NO_WRAP);
        if(!prefs.edit().putString("album",val).commit()) throw new java.io.IOException("settings");
    }
    int seconds(){return prefs.getInt("seconds",15);}
    void seconds(int value){
        if(value==10||value==15||value==30||value==60) prefs.edit().putInt("seconds",value).apply();
    }
    void clear(){prefs.edit().remove("album").commit();}
}
