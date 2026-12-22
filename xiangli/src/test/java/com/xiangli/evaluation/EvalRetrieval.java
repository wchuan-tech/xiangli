package com.xiangli.evaluation;

import com.xiangli.modules.ai.dto.ChatMessage;
import com.xiangli.modules.ai.embedding.ShopVectorIndexer;
import com.xiangli.modules.ai.retrieval.AiRetrievalService;
import com.xiangli.modules.shop.entity.Shop;
import com.xiangli.modules.shop.service.IShopService;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 复用现有 RAG 检索：
 * <ul>
 *   <li>{@code hybrid}：{@link AiRetrievalService#retrieve}（关键词 + 语义补位）；</li>
 *   <li>{@code semantic}：{@link ShopVectorIndexer#lookup}（纯向量，topK 可配）。</li>
 * </ul>
 * 当用例携带 {@code shopId} 时，按生产 {@code AiChatOrchestrator.prepare} 同样通过
 * {@link IShopService#getById} 预加载当前店铺并置于首位（去重后截断至 topK）。
 */
public class EvalRetrieval {

    private final AiRetrievalService aiRetrievalService;
    private final ShopVectorIndexer shopVectorIndexer;
    private final IShopService shopService;

    public EvalRetrieval(AiRetrievalService aiRetrievalService, ShopVectorIndexer shopVectorIndexer) {
        this(aiRetrievalService, shopVectorIndexer, null);
    }

    public EvalRetrieval(AiRetrievalService aiRetrievalService,
                         ShopVectorIndexer shopVectorIndexer,
                         IShopService shopService) {
        this.aiRetrievalService = aiRetrievalService;
        this.shopVectorIndexer = shopVectorIndexer;
        this.shopService = shopService;
    }

    public List<Shop> retrieve(EvalConfig.Retrieval cfg, String query) {
        return retrieve(cfg, query, List.of(), null);
    }

    public List<Shop> retrieve(EvalConfig.Retrieval cfg, String query,
                               List<EvalCase.Message> messages, Long shopId) {
        EvalConfig.Retrieval retrieval = cfg == null ? new EvalConfig.Retrieval() : cfg;
        int topK = Math.max(1, retrieval.getTopK());
        String strategy = retrieval.getStrategy() == null
                ? "hybrid" : retrieval.getStrategy().trim().toLowerCase(Locale.ROOT);

        List<Shop> shops;
        switch (strategy) {
            case "hybrid" -> {
                List<ChatMessage> chatMessages = messages == null || messages.isEmpty()
                        ? List.of(new ChatMessage("user", query))
                        : messages.stream().map(m -> new ChatMessage(m.role(), m.content())).toList();
                shops = aiRetrievalService.retrieve(chatMessages, query, shopId).shops();
            }
            case "semantic" -> shops = shopVectorIndexer.lookup(query, topK);
            default -> throw new IllegalArgumentException(
                    "不支持的检索策略: " + strategy + "（仅支持 hybrid / semantic）");
        }

        List<Shop> merged = new ArrayList<>();
        Set<Long> seen = new LinkedHashSet<>();
        // 与生产上下文预加载口径对齐：携带 shopId 时把当前店置于检索结果首位
        if (shopId != null && shopService != null) {
            Shop preloaded = shopService.getById(shopId);
            if (preloaded != null && preloaded.getId() != null && seen.add(preloaded.getId())) {
                merged.add(preloaded);
            }
        }
        if (shops != null) {
            for (Shop shop : shops) {
                if (merged.size() >= topK) {
                    break;
                }
                if (shop != null && shop.getId() != null && seen.add(shop.getId())) {
                    merged.add(shop);
                }
            }
        }
        return merged;
    }
}
