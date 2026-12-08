package org.commonlink

import org.commonlink.config.BillingProperties
import org.commonlink.config.BridgeProperties
import org.commonlink.config.DonationCapProperties
import org.commonlink.config.HelloAssoProperties
import org.commonlink.config.MollieConnectConfig
import org.commonlink.config.MollieProperties
import org.commonlink.config.OnchainConfig
import org.commonlink.config.PaymentsProperties
import org.commonlink.config.QontoProperties
import org.commonlink.config.RiskClassificationProperties
import org.commonlink.config.SanctionsProperties
import org.commonlink.config.SanctionsSyncProperties
import org.commonlink.config.SepaCreditorProperties
import org.commonlink.config.TechnicalAlertProperties
import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.boot.runApplication

@SpringBootApplication
@EnableConfigurationProperties(
    OnchainConfig::class,
    MollieProperties::class,
    MollieConnectConfig::class,
    RiskClassificationProperties::class,
    SanctionsProperties::class,
    SanctionsSyncProperties::class,
    DonationCapProperties::class,
    TechnicalAlertProperties::class,
    BridgeProperties::class,
    PaymentsProperties::class,
    HelloAssoProperties::class,
    QontoProperties::class,
    SepaCreditorProperties::class,
    BillingProperties::class,
)
class CommonLinkApplication

fun main(args: Array<String>) {
    runApplication<CommonLinkApplication>(*args)
}
