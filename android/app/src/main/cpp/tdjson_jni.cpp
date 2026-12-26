// Puente mínimo entre Kotlin y TDLib (interfaz tdjson).
//
// Se usa tdjson y no las clases Java de TDLib a propósito: evita SWIG y deja
// todo el diálogo en JSON, igual que hace la app del PC con GramJS (objetos
// JS). El JSON viaja como bytes para no romper los emojis de los nombres de
// archivo (NewStringUTF espera UTF-8 "modificado" y corta los de 4 bytes).

#include <jni.h>
#include <td/telegram/td_json_client.h>

#include <string>

namespace {

// td_json_client_* recibe una cadena C terminada en '\0'. Un jbyteArray de
// Kotlin NO lleva terminador, así que sin esta copia TDLib lee más allá del
// buffer, el JSON se corrompe y la petición se ignora en silencio (síntoma:
// la app se queda en «Conectando con Telegram…» para siempre).
std::string fromBytes(JNIEnv *env, jbyteArray array) {
    const jsize len = env->GetArrayLength(array);
    std::string text(static_cast<size_t>(len), '\0');
    if (len > 0) {
        env->GetByteArrayRegion(array, 0, len,
                                reinterpret_cast<jbyte *>(text.data()));
    }
    return text;
}

jbyteArray toBytes(JNIEnv *env, const char *text) {
    if (text == nullptr) return nullptr;
    size_t len = 0;
    while (text[len] != '\0') ++len;
    jbyteArray out = env->NewByteArray(static_cast<jsize>(len));
    if (out == nullptr) return nullptr;
    env->SetByteArrayRegion(out, 0, static_cast<jsize>(len),
                            reinterpret_cast<const jbyte *>(text));
    return out;
}

}  // namespace

extern "C" {

JNIEXPORT jlong JNICALL
Java_com_tgplusdrive_app_telegram_TdJson_create(JNIEnv *, jclass) {
    return reinterpret_cast<jlong>(td_json_client_create());
}

JNIEXPORT void JNICALL
Java_com_tgplusdrive_app_telegram_TdJson_send(JNIEnv *env, jclass, jlong client,
                                              jbyteArray request) {
    if (client == 0 || request == nullptr) return;
    // td_json_client_send copia la cadena, así que el std::string puede morir.
    const std::string text = fromBytes(env, request);
    td_json_client_send(reinterpret_cast<void *>(client), text.c_str());
}

JNIEXPORT jbyteArray JNICALL
Java_com_tgplusdrive_app_telegram_TdJson_receive(JNIEnv *env, jclass,
                                                 jlong client, jdouble timeout) {
    if (client == 0) return nullptr;
    return toBytes(env, td_json_client_receive(reinterpret_cast<void *>(client),
                                               timeout));
}

JNIEXPORT jbyteArray JNICALL
Java_com_tgplusdrive_app_telegram_TdJson_execute(JNIEnv *env, jclass,
                                                 jlong client, jbyteArray request) {
    if (client == 0 || request == nullptr) return nullptr;
    const std::string text = fromBytes(env, request);
    const char *result = td_json_client_execute(
        reinterpret_cast<void *>(client), text.c_str());
    return toBytes(env, result);
}

JNIEXPORT void JNICALL
Java_com_tgplusdrive_app_telegram_TdJson_destroy(JNIEnv *, jclass, jlong client) {
    if (client == 0) return;
    td_json_client_destroy(reinterpret_cast<void *>(client));
}

}  // extern "C"
