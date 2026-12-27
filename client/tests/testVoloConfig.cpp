#include <QSignalSpy>
#include <QTest>
#include <QDateTime>
#include <QUuid>

#include "core/controllers/voloConfig.h"
#include "secureQSettings.h"
#include "ui/controllers/updateUiController.h"
#include "version.h"
#include "utils/testCoreController.h"
#include "utils/testUtils.h"
#include "vpnConnection.h"

class TestVoloConfig : public QObject
{
    Q_OBJECT

private:
    TestCoreController *m_coreController = nullptr;
    SecureQSettings *m_settings = nullptr;

private slots:
    void initTestCase()
    {
        qInfo("VoloConfigTest: settings");
        const QString testOrg = "AmneziaVPN-Test-" + QUuid::createUuid().toString();
        m_settings = new SecureQSettings(testOrg, "amnezia-client", nullptr, false);
        qInfo("VoloConfigTest: VPN connection");
        auto vpnConnection = QSharedPointer<VpnConnection>::create(nullptr, nullptr);
        qInfo("VoloConfigTest: core controller");
        m_coreController = new TestCoreController(vpnConnection, m_settings, nullptr, this);
        qInfo("VoloConfigTest: initialized");
    }

    void cleanupTestCase()
    {
        m_settings->clearSettings();
        delete m_coreController;
        delete m_settings;
    }

    void init()
    {
        m_settings->clearSettings();
        m_coreController->m_serversRepository->invalidateCache();
    }

    void parsesSharedPolicy()
    {
        const QByteArray json = R"({"build":6,"update_flag":"green","config_version":3,"check_minutes":15,"apk_urls":["https://example.invalid/volo.apk"],"app_packages":["ru.rostel"]})";
        VoloConfig config;
        QVERIFY(config.parse(json));
        QCOMPARE(config.build(), 6);
        QCOMPARE(config.configVersion(), 3);
        QCOMPARE(config.checkMinutes(), 15);
        QVERIFY(config.updateEnabled());
        QVERIFY(config.hasUpdate());
        QCOMPARE(config.updateUrls().size(), 1);
        QCOMPARE(config.appPackages(), QStringList({ "ru.rostel" }));
    }

    void acceptsSupportedFlagForms()
    {
        for (const QByteArray &flag : { QByteArray("true"), QByteArray("\"green\""), QByteArray("\"TRUE\""), QByteArray("1") }) {
            const QByteArray json = QByteArray("{\"build\":5,\"update_flag\":") + flag
                    + ",\"config_version\":1,\"check_minutes\":30}";
            VoloConfig config;
            QVERIFY(config.parse(json));
            QVERIFY(config.updateEnabled());
            QVERIFY(!config.hasUpdate());
        }
    }

    void rejectsDisabledAndMalformedPolicy()
    {
        VoloConfig config;
        QVERIFY(!config.parse("not json"));
        QVERIFY(!config.parse("[]"));
        QVERIFY(!config.parse("{}"));
        QVERIFY(!config.parse("{\"build\":6,\"config_version\":1,\"check_minutes\":30}"));
        QVERIFY(config.parse("{\"build\":6,\"update_flag\":\"red\",\"config_version\":1,\"check_minutes\":1}"));
        QVERIFY(!config.updateEnabled());
        QCOMPARE(config.checkMinutes(), 5);
        QVERIFY(!config.parse("{\"build\":6,\"update_flag\":true,\"config_version\":\"x\",\"check_minutes\":30}"));
    }

    void appliesConfigVersionOnlyAfterBaseline()
    {
        const QByteArray version2 = R"({"build":5,"update_flag":true,"config_version":2,"check_minutes":30})";
        QCOMPARE(VoloConfig::appliedVersion(version2), 2);
        QVERIFY(!VoloConfig::needsReload(version2, 0));
        QVERIFY(VoloConfig::needsReload(version2, 1));
        QVERIFY(!VoloConfig::needsReload(version2, 2));
        QVERIFY(!VoloConfig::needsReload("invalid", 1));
        QCOMPARE(VoloConfig::appliedVersion("invalid"), 0);
    }

    void resolvesEncryptedPremiumKey()
    {
        const QString key = QStringLiteral("vpn://test-not-a-real-key");
        const QByteArray nonce(12, '\x23');
        const QByteArray encrypted = VoloConfig::encryptPremiumKeyForTest(key, nonce);
        QVERIFY(!encrypted.isEmpty());
        const QString encoded = QString::fromLatin1(encrypted.toBase64());
        QCOMPARE(VoloConfig::decryptPremiumKey(encoded), key);

        const QByteArray json = QByteArray("{\"build\":5,\"update_flag\":true,\"config_version\":1,\"check_minutes\":30,\"premium_key_enc\":\"")
                + encoded.toUtf8() + "\"}";
        VoloConfig config;
        QVERIFY(config.parse(json));
        QCOMPARE(config.resolvePremiumKey(), key);
        QVERIFY(config.resolvedJson().contains("premium_key"));
        QVERIFY(!config.resolvedJson().contains("premium_key_enc"));
    }

    void rejectsInvalidSecretWithoutLoggingIt()
    {
        const QString marker = QStringLiteral("vpn://must-not-appear-in-test-output");
        const QByteArray encrypted = VoloConfig::encryptPremiumKeyForTest(marker, QByteArray(12, '\x42'));
        QVERIFY(!encrypted.isEmpty());
        QByteArray tampered = encrypted;
        tampered[tampered.size() - 1] = tampered.at(tampered.size() - 1) ^ 1;
        QVERIFY(VoloConfig::decryptPremiumKey(QString::fromLatin1(tampered.toBase64())).isEmpty());
        QVERIFY(VoloConfig::decryptPremiumKey("bad").isEmpty());
        QVERIFY(VoloConfig::decryptPremiumKey(QString()).isEmpty());
    }

    void malformedRemoteDataDoesNotChangeExistingServers()
    {
        const QString key = amnezia::test::getEnvValue("THIRD_PARTY_XRAY_VPN_KEY");
        if (!amnezia::test::isEnvValueConfigured(key)) {
            QSKIP("Set THIRD_PARTY_XRAY_VPN_KEY");
        }
        auto result = m_coreController->m_importCoreController->extractConfigFromData(key);
        m_coreController->m_importCoreController->importConfig(result.config);
        QCOMPARE(m_coreController->m_serversRepository->serversCount(), 1);
        m_coreController->applyVoloRemoteConfig("not json", "", false, false);
        QCOMPARE(m_coreController->m_serversRepository->serversCount(), 1);
        m_coreController->applyVoloRemoteConfig("{\"premium_key\":\"vpn://replacement\"}", "", false, false);
        QCOMPARE(m_coreController->m_serversRepository->serversCount(), 1);
    }

    void reportsVoloBuildIdentity()
    {
        const QString version = m_coreController->m_settingsController->getAppVersion();
        QVERIFY(version.startsWith(QString("Volo One build %1").arg(VoloConfig::currentBuild)));
        QVERIFY(version.contains(QDateTime::currentDateTime().toString("MMM d yyyy")));
        QVERIFY(!version.startsWith(QString(APP_VERSION)));
    }

    void greenUpdateFlagFeedsSharedUiState()
    {
        UpdateUiController *ui = m_coreController->findChild<UpdateUiController *>();
        QVERIFY(ui);
        QSignalSpy found(ui, &UpdateUiController::updateFound);
        const QByteArray config = R"({"build":6,"update_flag":"green","config_version":2,"check_minutes":30,"apk_urls":["https://example.invalid/volo-windows.exe"]})";
        m_coreController->m_updateController->applyVoloConfig(config);
        QCOMPARE(found.count(), 1);
        QCOMPARE(ui->getVersion(), QString("Volo One build 6"));
        QVERIFY(ui->getDescription().contains(QDateTime::currentDateTime().toString(Qt::ISODate).left(10)));
        QCOMPARE(ui->getUpdateState(), static_cast<int>(UpdateState::State::Idle));

        QSignalSpy notFound(ui, &UpdateUiController::updateNotFound);
        m_coreController->m_updateController->applyVoloConfig(
                R"({"build":5,"update_flag":"red","config_version":2,"check_minutes":30,"apk_urls":[]})");
        QCOMPARE(notFound.count(), 1);
    }
};

QTEST_MAIN(TestVoloConfig)
#include "testVoloConfig.moc"
