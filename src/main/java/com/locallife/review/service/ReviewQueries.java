package com.locallife.review.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.locallife.review.entity.Review;

/** 评价查询条件的小工厂：订单号定位一单一评，写路径与订单评价读路径共用。 */
final class ReviewQueries {

    private ReviewQueries() {
    }

    static LambdaQueryWrapper<Review> byOrderNo(String orderNo) {
        return new LambdaQueryWrapper<Review>().eq(Review::getOrderNo, orderNo);
    }
}
