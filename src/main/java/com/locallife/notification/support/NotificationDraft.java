package com.locallife.notification.support;

/**
 * 一条站内通知的领域无关内容：类型、标题、正文与引用。
 * <p>
 * 商户通知表和用户通知表的落库字段完全同构，只有收件人列（merchant_id / user_id）不同；
 * 收件人 id 因此单独作为方法参数，避免把「发给谁」和「发什么」混在一个对象里、调用时传错人。
 * 具体通知类型常量（TYPE_* / REF_*）仍由各自的领域类决定。
 */
public record NotificationDraft(String type, String title, String content, String refType, String refId) {}
