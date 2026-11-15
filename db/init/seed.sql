SET NAMES utf8mb4;
USE locallife;

INSERT INTO merchant (id,name,category,address,avg_price,rating,has_private_room,metro_distance_m,spicy_level,status) VALUES
(1,'蜀九香火锅 · 国贸店','火锅','朝阳区建国路 88 号 SKP 对面',128.00,4.7,1,200,3,1),
(2,'江南小厨 · 双井店','江浙菜','朝阳区双井桥东 300 米',88.00,4.5,0,500,0,1),
(3,'拾光咖啡 · 大望路店','咖啡','朝阳区大望路 SOHO 现代城 1 层',35.00,4.6,0,150,0,1),
(4,'炭火烤肉家 · 三里屯店','烧烤','朝阳区三里屯太古里南区 B1',150.00,4.4,1,800,1,1);

INSERT INTO product (id,merchant_id,title,description,original_price,sale_price,stock,sold_count,status) VALUES
(1,1,'双人牛油火锅套餐','招牌牛油锅底 + 手切黄牛肉 + 6 款时蔬 + 2 杯酸梅汤',256.00,168.00,100,0,1),
(2,1,'四人聚餐套餐','鸳鸯锅底 + 鲜毛肚 + 黄喉 + 牛肉双拼 + 8 款时蔬',488.00,328.00,50,0,1),
(3,2,'两人江浙家常菜','清蒸鲈鱼 + 龙井虾仁 + 时蔬 + 米饭两碗',196.00,138.00,100,0,1),
(4,2,'单人商务午餐','一荤一素 + 例汤 + 米饭',58.00,39.00,200,0,1),
(5,3,'精品手冲咖啡','当日单品豆手冲 + 小饼干',48.00,32.00,300,0,1),
(6,3,'双人下午茶套餐','两杯拿铁 + 提拉米苏 + 可颂',136.00,88.00,150,0,1),
(7,4,'双人烤肉套餐','牛五花 + 猪颈肉 + 鸡翅 + 生菜拼盘 + 2 杯饮料',298.00,198.00,80,0,1),
(8,4,'四人畅吃套餐','烤肉拼盘 4 份 + 小菜无限续 + 4 杯饮料',598.00,398.00,30,0,1);

INSERT INTO coupon_template (id,merchant_id,title,threshold_amount,discount_amount,total_count,issued_count,per_user_limit,valid_days,status) VALUES
(1,NULL,'新人礼 · 满 100 减 20',100.00,20.00,10000,0,1,7,1),
(2,1,'火锅专享 · 满 200 减 50',200.00,50.00,1000,0,1,7,1),
(3,3,'咖啡时光 · 满 30 减 10',30.00,10.00,2000,0,1,7,1);
-- 调试账号：账号 admin / 密码 admin
-- 注意：phone 列存的是 'admin'，不满足手机号正则，只能走登录，不能走注册
-- is_admin = 1：只有管理员能查退款/对账这类运维数据
INSERT INTO `user` (phone, nickname, password_hash, status, is_admin)
VALUES ('admin', '调试账号', '$2a$10$SdJQjhTLWCLksivFhK4wuu7DsBC6TrIa6q8MSL0Nas2G.WyzgAWLK', 0, 1)
ON DUPLICATE KEY UPDATE password_hash = VALUES(password_hash), is_admin = 1;