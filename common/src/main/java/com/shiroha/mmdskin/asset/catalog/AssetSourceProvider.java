package com.shiroha.mmdskin.asset.catalog;

/** Ordered providers may resolve source identity immediately from a published index or defer to a later tick. */
@FunctionalInterface
public interface AssetSourceProvider {
    ModelCatalogEntry find(Query query);

    record Query(String modelName, String contentHash, String relayHash, ModelSidecar.Height height) {}
}
