#include "voloConfigFetcher.h"

#include <QNetworkAccessManager>
#include <QNetworkReply>
#include <QNetworkRequest>
#include <QSharedPointer>
#include <QUrl>

#include "voloConfig.h"

namespace
{
    const QString repo = QStringLiteral("volosati-team/VoloAmnezia");
    const QString branch = QStringLiteral("volo-oneclick");
    const QString configPath = QStringLiteral("volo-config/volo-config.json");
    const QString sitesPath = QStringLiteral("volo-config/volo-sites.json");
    constexpr int maxTextBytes = 4 * 1024 * 1024;

    QStringList mirrors(const QString &path)
    {
        return {
            QStringLiteral("https://raw.githubusercontent.com/%1/%2/%3").arg(repo, branch, path),
            QStringLiteral("https://cdn.statically.io/gh/%1@%2/%3").arg(repo, branch, path),
            QStringLiteral("https://api.github.com/repos/%1/contents/%2?ref=%3").arg(repo, path, branch),
            QStringLiteral("https://cdn.jsdelivr.net/gh/%1@%2/%3").arg(repo, branch, path),
            QStringLiteral("https://fastly.jsdelivr.net/gh/%1@%2/%3").arg(repo, branch, path)
        };
    }

    struct FetchState {
        QByteArray config;
        QByteArray sites;
        bool configDone = false;
        bool sitesDone = false;
        int remaining = 10;
        bool emitted = false;
    };
}

VoloConfigFetcher::VoloConfigFetcher(QNetworkAccessManager *networkManager, QObject *parent)
    : QObject(parent), m_networkManager(networkManager)
{
}

void VoloConfigFetcher::fetch()
{
    auto state = QSharedPointer<FetchState>::create();
    const QList<QPair<QStringList, bool>> requests = {
        { mirrors(configPath), true },
        { mirrors(sitesPath), false }
    };

    for (const auto &entry : requests) {
        for (const QString &url : entry.first) {
            QNetworkRequest request(QUrl(url));
            request.setTransferTimeout(15000);
            request.setRawHeader("User-Agent", "VoloAmnezia");
            if (url.contains(QStringLiteral("api.github.com"))) {
                request.setRawHeader("Accept", "application/vnd.github.v3.raw");
            }
            QNetworkReply *reply = m_networkManager->get(request);
            connect(reply, &QNetworkReply::finished, this, [this, state, entry, reply]() {
                if (state->emitted) {
                    reply->deleteLater();
                    return;
                }

                if (!(entry.second ? state->configDone : state->sitesDone)
                        && reply->error() == QNetworkReply::NoError) {
                    const QByteArray body = reply->readAll();
                    if (!body.isEmpty() && body.size() <= maxTextBytes) {
                        bool valid = true;
                        if (entry.second) {
                            VoloConfig config;
                            valid = config.parse(body);
                        }
                        if (valid) {
                            if (entry.second) {
                                state->configDone = true;
                                state->config = body;
                            } else {
                                state->sitesDone = true;
                                state->sites = body;
                            }
                        }
                    }
                }

                --state->remaining;
                if (state->remaining == 0 || (state->configDone && state->sitesDone)) {
                    state->emitted = true;
                    VoloConfig config;
                    const bool ok = state->configDone && config.parse(state->config);
                    const int build = ok ? config.build() : 0;
                    emit finished(ok, ok ? QString::fromUtf8(state->config) : QString(),
                                  ok ? QString::fromUtf8(state->sites) : QString(), build);
                }
                reply->deleteLater();
            });
        }
    }
}
