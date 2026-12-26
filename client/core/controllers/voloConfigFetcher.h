#ifndef VOLOCONFIGFETCHER_H
#define VOLOCONFIGFETCHER_H

#include <QByteArray>
#include <QObject>
#include <QString>

class QNetworkAccessManager;

class VoloConfigFetcher : public QObject
{
    Q_OBJECT
public:
    explicit VoloConfigFetcher(QNetworkAccessManager *networkManager, QObject *parent = nullptr);

    void fetch();

signals:
    void finished(bool ok, const QString &configJson, const QString &sitesJson, int build);

private:
    QNetworkAccessManager *m_networkManager;
};

#endif
