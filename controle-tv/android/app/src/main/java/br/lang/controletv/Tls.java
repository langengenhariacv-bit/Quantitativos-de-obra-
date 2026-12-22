package br.lang.controletv;

import android.content.SharedPreferences;

import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;

import javax.net.ssl.X509TrustManager;

/**
 * As TVs usam certificado próprio, sem autoridade que o confirme. Guarda o da primeira conexão
 * e exige o mesmo nas próximas.
 */
final class Tls {

    private Tls() {
    }

    /**
     * Aceita qualquer certificado. Só serve para o pareamento do Google TV, em que o código digitado
     * confirma o certificado da TV antes de ele ser guardado.
     */
    static X509TrustManager unchecked() {
        return new X509TrustManager() {
            @Override
            public void checkClientTrusted(X509Certificate[] chain, String authType) throws CertificateException {
                throw new CertificateException("client certificates not supported");
            }

            @Override
            public void checkServerTrusted(X509Certificate[] chain, String authType) {
                // Conferido depois, pelo código que aparece na TV.
            }

            @Override
            public X509Certificate[] getAcceptedIssuers() {
                return new X509Certificate[0];
            }
        };
    }

    static X509TrustManager pinned(final SharedPreferences prefs, final String prefKey) {
        return new X509TrustManager() {
            @Override
            public void checkClientTrusted(X509Certificate[] chain, String authType) throws CertificateException {
                throw new CertificateException("client certificates not supported");
            }

            @Override
            public void checkServerTrusted(X509Certificate[] chain, String authType) throws CertificateException {
                if (chain == null || chain.length == 0) {
                    throw new CertificateException("empty certificate chain");
                }
                String leaf = LgTv.sha256(chain[0]);
                String pinned = prefs.getString(prefKey, null);
                if (pinned == null) {
                    prefs.edit().putString(prefKey, leaf).apply();
                } else if (!pinned.equals(leaf)) {
                    throw new CertificateException("TV certificate changed");
                }
            }

            @Override
            public X509Certificate[] getAcceptedIssuers() {
                return new X509Certificate[0];
            }
        };
    }
}
