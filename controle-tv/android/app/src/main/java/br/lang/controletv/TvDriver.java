package br.lang.controletv;

/** O que cada marca de TV precisa saber fazer pelo Wi-Fi. */
interface TvDriver {

    interface Listener {
        /** Estados: connecting, prompt, code, codebad, connected, refused, offline, error, sub, repair, limited. */
        void onState(String state, String detail);
    }

    void connect(String ip);

    void reconnectIfNeeded();

    /** Fecha a conexão e apaga o pareamento guardado. */
    void forget();

    void close();

    boolean isConnected();

    /** Teclas com os nomes usados na tela (UP, ENTER, VOLUMEUP...). Devolve false se não houver como enviar. */
    boolean key(String name);

    /** Abre um app pelo nome curto: netflix, youtube, prime, disney, globoplay. */
    boolean app(String name);

    /** Segura ou solta uma tecla. Devolve false se a TV só aceita toques curtos. */
    default boolean hold(String name, boolean down) {
        return false;
    }

    boolean text(String text);
}
