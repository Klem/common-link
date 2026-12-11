package org.commonlink.config

import org.springframework.boot.context.properties.ConfigurationProperties

/**
 * `onchain.*` settings. Secrets ([recorderPk], [curatorPk], [donorAddressSecret], [associationAddressSecret]) come from
 * environment variables; outside the `local` / `test` profiles, [OnchainSecretsGuard] refuses startup on a missing or
 * publicly known value. [toString] masks every secret.
 */
@ConfigurationProperties(prefix = "onchain")
data class OnchainConfig(
    val rpcUrl: String,
    val chainId: Long,
    val registryAddress: String,
    val recorderPk: String,
    val curatorPk: String,
    val pollingIntervalMs: Long,
    val receiptTimeoutMs: Long,
    val donorAddressSecret: String,
    val associationAddressSecret: String,
    val mock: Boolean = false,
    val worker: WorkerConfig,
) {
    data class WorkerConfig(
        val enabled: Boolean,
        val batchSize: Int,
        val fixedDelayMs: Long,
    )

    override fun toString(): String =
        "OnchainConfig(rpcUrl=$rpcUrl, chainId=$chainId, registryAddress=$registryAddress, " +
        "recorderPk=***, curatorPk=***, pollingIntervalMs=$pollingIntervalMs, " +
        "receiptTimeoutMs=$receiptTimeoutMs, donorAddressSecret=***, associationAddressSecret=***, worker=$worker)"
}
