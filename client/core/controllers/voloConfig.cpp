#include "voloConfig.h"

#include <QJsonDocument>
#include <QJsonValue>

#include <openssl/evp.h>

namespace
{
    constexpr int nonceSize = 12;
    constexpr int tagSize = 16;
    constexpr int keySize = 32;

    const int keyPartsA[keySize] = {
        109, 209, 222, 99, 233, 138, 102, 119, 238, 112, 86, 94, 189, 71, 31, 11,
        20, 52, 123, 212, 41, 218, 130, 79, 153, 187, 177, 166, 149, 53, 47, 192
    };

    const int keyPartsB[keySize] = {
        19, 24, 30, 91, 12, 127, 153, 79, 119, 189, 250, 244, 103, 133, 58, 86,
        239, 186, 225, 126, 195, 99, 187, 124, 116, 247, 86, 39, 41, 97, 20, 17
    };

    QByteArray secret()
    {
        QByteArray result(keySize, Qt::Uninitialized);
        for (int i = 0; i < keySize; ++i) {
            result[i] = static_cast<char>(keyPartsA[i] ^ keyPartsB[i]);
        }
        return result;
    }

    QStringList strings(const QJsonValue &value)
    {
        QStringList result;
        if (!value.isArray()) {
            return result;
        }
        for (const QJsonValue &item : value.toArray()) {
            if (item.isString() && !item.toString().isEmpty()) {
                result.append(item.toString());
            }
        }
        return result;
    }

    bool enabled(const QJsonValue &value)
    {
        if (value.isBool()) {
            return value.toBool();
        }
        if (value.isString()) {
            const QString text = value.toString().trimmed();
            return text.compare(QStringLiteral("green"), Qt::CaseInsensitive) == 0
                    || text.compare(QStringLiteral("true"), Qt::CaseInsensitive) == 0;
        }
        if (value.isDouble()) {
            return value.toDouble() != 0;
        }
        return false;
    }
}

bool VoloConfig::parse(const QByteArray &json)
{
    *this = VoloConfig();

    QJsonParseError error;
    const QJsonDocument document = QJsonDocument::fromJson(json, &error);
    if (error.error != QJsonParseError::NoError || !document.isObject()) {
        return false;
    }

    const QJsonObject object = document.object();
    if (object.value(QStringLiteral("update_flag")).isUndefined()
            || object.value(QStringLiteral("config_version")).isUndefined()
            || object.value(QStringLiteral("check_minutes")).isUndefined()
            || object.value(QStringLiteral("build")).isUndefined()) {
        return false;
    }

    m_updateEnabled = enabled(object.value(QStringLiteral("update_flag")));
    m_configVersion = object.value(QStringLiteral("config_version")).toInt(-1);
    m_build = object.value(QStringLiteral("build")).toInt(-1);
    m_checkMinutes = object.value(QStringLiteral("check_minutes")).toInt(30);
    m_updateUrls = strings(object.value(QStringLiteral("apk_urls")));
    m_appPackages = strings(object.value(QStringLiteral("app_packages")));
    m_premiumKey = object.value(QStringLiteral("premium_key")).toString();
    m_premiumKeyEncrypted = object.value(QStringLiteral("premium_key_enc")).toString();

    if (m_configVersion < 0 || m_build < 0 || m_checkMinutes < 0) {
        return false;
    }
    m_checkMinutes = qMax(5, m_checkMinutes);
    m_valid = true;
    return true;
}

QString VoloConfig::resolvePremiumKey() const
{
    if (!m_premiumKeyEncrypted.isEmpty()) {
        const QString key = decryptPremiumKey(m_premiumKeyEncrypted);
        if (key.startsWith(QStringLiteral("vpn://"))) {
            return key;
        }
    }
    if (m_premiumKey.startsWith(QStringLiteral("vpn://"))) {
        return m_premiumKey;
    }
    return QString();
}

QString VoloConfig::resolvedJson() const
{
    QJsonObject object;
    object.insert(QStringLiteral("app_packages"), QJsonArray::fromStringList(m_appPackages));
    const QString premiumKey = resolvePremiumKey();
    if (!premiumKey.isEmpty()) {
        object.insert(QStringLiteral("premium_key"), premiumKey);
    }
    return QString::fromUtf8(QJsonDocument(object).toJson(QJsonDocument::Compact));
}

int VoloConfig::appliedVersion(const QByteArray &json)
{
    VoloConfig config;
    if (!config.parse(json)) {
        return 0;
    }
    return config.configVersion();
}

bool VoloConfig::needsReload(const QByteArray &json, int appliedVersion)
{
    VoloConfig config;
    if (!config.parse(json)) {
        return false;
    }
    return appliedVersion > 0 && config.configVersion() > 0 && config.configVersion() != appliedVersion;
}

QString VoloConfig::decryptPremiumKey(const QString &encoded)
{
    const QByteArray blob = QByteArray::fromBase64(encoded.toUtf8());
    if (blob.size() <= nonceSize + tagSize) {
        return QString();
    }

    const QByteArray key = secret();
    EVP_CIPHER_CTX *context = EVP_CIPHER_CTX_new();
    if (!context) {
        return QString();
    }

    QByteArray plain(blob.size() - nonceSize - tagSize, Qt::Uninitialized);
    int length = 0;
    int finalLength = 0;
    bool ok = EVP_DecryptInit_ex(context, EVP_aes_256_gcm(), nullptr,
                                 reinterpret_cast<const unsigned char *>(key.constData()),
                                 reinterpret_cast<const unsigned char *>(blob.constData())) == 1;
    if (ok) {
        ok = EVP_DecryptUpdate(context, reinterpret_cast<unsigned char *>(plain.data()), &length,
                               reinterpret_cast<const unsigned char *>(blob.constData() + nonceSize),
                               blob.size() - nonceSize - tagSize) == 1;
    }
    if (ok) {
        ok = EVP_CIPHER_CTX_ctrl(context, EVP_CTRL_GCM_SET_TAG, tagSize,
                                 const_cast<unsigned char *>(reinterpret_cast<const unsigned char *>(
                                         blob.constData() + blob.size() - tagSize))) == 1;
    }
    if (ok) {
        ok = EVP_DecryptFinal_ex(context, reinterpret_cast<unsigned char *>(plain.data()) + length, &finalLength) == 1;
    }
    EVP_CIPHER_CTX_free(context);

    if (!ok) {
        plain.fill('\0');
        return QString();
    }
    plain.resize(length + finalLength);
    const QString result = QString::fromUtf8(plain);
    plain.fill('\0');
    return result;
}

QByteArray VoloConfig::encryptPremiumKeyForTest(const QString &plainKey, const QByteArray &nonce)
{
    if (nonce.size() != nonceSize) {
        return QByteArray();
    }

    const QByteArray key = secret();
    const QByteArray plain = plainKey.toUtf8();
    EVP_CIPHER_CTX *context = EVP_CIPHER_CTX_new();
    if (!context) {
        return QByteArray();
    }

    QByteArray encrypted(plain.size(), Qt::Uninitialized);
    QByteArray tag(tagSize, Qt::Uninitialized);
    int length = 0;
    int finalLength = 0;
    bool ok = EVP_EncryptInit_ex(context, EVP_aes_256_gcm(), nullptr,
                                 reinterpret_cast<const unsigned char *>(key.constData()),
                                 reinterpret_cast<const unsigned char *>(nonce.constData())) == 1;
    if (ok) {
        ok = EVP_EncryptUpdate(context, reinterpret_cast<unsigned char *>(encrypted.data()), &length,
                               reinterpret_cast<const unsigned char *>(plain.constData()), plain.size()) == 1;
    }
    if (ok) {
        ok = EVP_EncryptFinal_ex(context, reinterpret_cast<unsigned char *>(encrypted.data()) + length, &finalLength) == 1;
    }
    if (ok) {
        ok = EVP_CIPHER_CTX_ctrl(context, EVP_CTRL_GCM_GET_TAG, tagSize, tag.data()) == 1;
    }
    EVP_CIPHER_CTX_free(context);

    if (!ok) {
        return QByteArray();
    }
    encrypted.resize(length + finalLength);
    return nonce + encrypted + tag;
}
