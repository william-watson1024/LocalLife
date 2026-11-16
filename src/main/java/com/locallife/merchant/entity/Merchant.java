package com.locallife.merchant.entity;

import com.baomidou.mybatisplus.annotation.*;
import lombok.Data;
import java.math.BigDecimal;
import java.time.LocalDateTime;

@Data
@TableName("merchant")
public class Merchant {
    @TableId(type = IdType.AUTO)
    private Long id;
    private String name;
    private String category;
    private String address;
    private String phone;
    private String businessHours;
    private BigDecimal latitude;
    private BigDecimal longitude;
    private String tags;
    private BigDecimal avgPrice;
    private BigDecimal rating;
    private Integer hasPrivateRoom;
    private Integer metroDistanceM;
    private Integer spicyLevel;
    private Integer status;
    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createdAt;
    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updatedAt;
}