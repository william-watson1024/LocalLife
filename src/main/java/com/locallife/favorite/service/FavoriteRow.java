package com.locallife.favorite.service;

/**
 * 收藏列表行：商家行与套餐行字段不同，用 sealed 接口区分，
 * 避免两种行都塞进一个「大而全」的对象、把无关字段序列化给前端。
 */
public sealed interface FavoriteRow permits MerchantFavoriteRow, ProductFavoriteRow {
}
