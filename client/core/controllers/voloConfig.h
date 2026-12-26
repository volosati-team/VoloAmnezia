#ifndef VOLOCONFIG_H
#define VOLOCONFIG_H

#include <QByteArray>
#include <QJsonArray>
#include <QJsonObject>
#include <QString>
#include <QStringList>

class VoloConfig
{
public:
    static constexpr int currentBuild = 5;

    bool parse(const QByteArray &json);

    bool isValid() const { return m_valid; }
    bool updateEnabled() const { return m_updateEnabled; }
    int configVersion() const { return m_configVersion; }
    int checkMinutes() const { return m_checkMinutes; }
    int build() const { return m_build; }
    bool hasUpdate() const { return m_build > currentBuild; }
    QStringList updateUrls() const { return m_updateUrls; }
    QStringList appPackages() const { return m_appPackages; }
    QString resolvePremiumKey() const;
    QString resolvedJson() const;

    static int appliedVersion(const QByteArray &json);
    static bool needsReload(const QByteArray &json, int appliedVersion);
    static QString decryptPremiumKey(const QString &encoded);
    static QByteArray encryptPremiumKeyForTest(const QString &plainKey, const QByteArray &nonce);

private:
    bool m_valid = false;
    bool m_updateEnabled = false;
    int m_configVersion = 0;
    int m_checkMinutes = 30;
    int m_build = 0;
    QString m_premiumKey;
    QString m_premiumKeyEncrypted;
    QStringList m_updateUrls;
    QStringList m_appPackages;
};

#endif
