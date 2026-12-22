package com.xiangli.evaluation;

import com.xiangli.modules.ai.embedding.ShopVectorIndexer;
import com.xiangli.modules.ai.retrieval.AiRetrievalService;
import com.xiangli.modules.shop.entity.Shop;
import com.xiangli.modules.shop.service.IShopService;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** 校验 EvalRetrieval 对 shop_id 预加载上下文的口径与 Recall@K/MRR 行为（不启 Spring、不调 LLM）。 */
class EvalRetrievalTest {

    private static Shop shop(long id) {
        Shop s = new Shop();
        s.setId(id);
        return s;
    }

    @Test
    void hybrid_preloads_shop_context_so_single_shop_recall_and_mrr_are_one() {
        AiRetrievalService aiRetrieval = mock(AiRetrievalService.class);
        ShopVectorIndexer indexer = mock(ShopVectorIndexer.class);
        IShopService shopService = mock(IShopService.class);

        when(aiRetrieval.retrieve(any(), eq("请介绍这家店的评分和人均"), eq(3L)))
                .thenReturn(new AiRetrievalService.Result(List.of(), false, null));
        when(shopService.getById(3L)).thenReturn(shop(3L));

        EvalConfig.Retrieval cfg = new EvalConfig.Retrieval();
        cfg.setStrategy("hybrid");
        cfg.setTopK(5);

        List<Shop> shops = new EvalRetrieval(aiRetrieval, indexer, shopService)
                .retrieve(cfg, "请介绍这家店的评分和人均", List.of(), 3L);
        List<String> docIds = shops.stream().map(s -> "shop-" + s.getId()).toList();

        assertEquals(List.of("shop-3"), docIds);
        assertEquals(1.0, EvalMetrics.recallAtK(docIds, List.of("shop-3"), 5), 1e-9);
        assertEquals(1.0, EvalMetrics.reciprocalRank(docIds, List.of("shop-3"), 5), 1e-9);
    }

    @Test
    void semantic_puts_preloaded_shop_first_dedupes_and_limits_to_top_k() {
        AiRetrievalService aiRetrieval = mock(AiRetrievalService.class);
        ShopVectorIndexer indexer = mock(ShopVectorIndexer.class);
        IShopService shopService = mock(IShopService.class);

        when(shopService.getById(27L)).thenReturn(shop(27L));
        when(indexer.lookup(eq("那它的营业时间和地址呢"), anyInt()))
                .thenReturn(List.of(shop(9L), shop(27L), shop(12L)));

        EvalConfig.Retrieval cfg = new EvalConfig.Retrieval();
        cfg.setStrategy("semantic");
        cfg.setTopK(2);

        List<Shop> shops = new EvalRetrieval(aiRetrieval, indexer, shopService)
                .retrieve(cfg, "那它的营业时间和地址呢", List.of(), 27L);
        List<String> docIds = shops.stream().map(s -> "shop-" + s.getId()).toList();

        assertEquals(List.of("shop-27", "shop-9"), docIds);
        assertEquals(1.0, EvalMetrics.recallAtK(docIds, List.of("shop-27"), 2), 1e-9);
        assertEquals(1.0, EvalMetrics.reciprocalRank(docIds, List.of("shop-27"), 2), 1e-9);
    }

    @Test
    void null_shop_id_skips_shop_service_and_missing_shop_is_ignored() {
        AiRetrievalService aiRetrieval = mock(AiRetrievalService.class);
        ShopVectorIndexer indexer = mock(ShopVectorIndexer.class);
        IShopService shopService = mock(IShopService.class);

        when(aiRetrieval.retrieve(any(), eq("推荐评分高的店"), eq(null)))
                .thenReturn(new AiRetrievalService.Result(List.of(shop(3L), shop(9L)), true, null));
        when(aiRetrieval.retrieve(any(), eq("这家店地址"), eq(999L)))
                .thenReturn(new AiRetrievalService.Result(List.of(), false, null));
        when(shopService.getById(999L)).thenReturn(null);

        EvalConfig.Retrieval cfg = new EvalConfig.Retrieval();
        EvalRetrieval retrieval = new EvalRetrieval(aiRetrieval, indexer, shopService);

        assertEquals(List.of(3L, 9L),
                retrieval.retrieve(cfg, "推荐评分高的店", List.of(), null).stream().map(Shop::getId).toList());
        verifyNoInteractions(shopService);

        assertEquals(List.of(), retrieval.retrieve(cfg, "这家店地址", List.of(), 999L));
    }
}
