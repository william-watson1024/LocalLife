-- 商家演示数据：30 个店长账号 + 30 个下架菜品样例 + 6 个售罄套餐。
-- 用途：已有数据卷不会重跑 seed.sql，用本脚本补齐 feat/merchant-seed 的演示数据，不动存量订单/券。
-- 幂等：staff 按主键/手机号冲突更新，菜品 INSERT IGNORE，售罄只改 stock，可重复执行。
-- 用法（PowerShell 管道中文容易乱码，先 docker cp 再重定向）：
--   docker cp db\migrate\014-merchant-demo-data.sql ll-mysql:/tmp/014.sql
--   docker exec ll-mysql sh -c "mysql --default-character-set=utf8mb4 -uroot -proot123 locallife < /tmp/014.sql"

SET NAMES utf8mb4;
USE locallife;

-- 30 家商家各一个店长，手机号 13800000001-13800000030；密码 hash 与 13800000001 相同。
-- 空数据卷由 seed.sql 一次建好；已有数据卷只跑本段补齐 id 2-30，冲突时更新归属/名称/hash/状态。
INSERT INTO merchant_staff (id,merchant_id,phone,name,password_hash,status) VALUES
(2,2,'13800000002','巴蜀人家店长','$2a$10$mjQjKGXz7mSxMjaImk8MROcneGEzTtwI3hs8PkFFS9kMysz/JMX7S',0),
(3,3,'13800000003','牛很鲜店长','$2a$10$mjQjKGXz7mSxMjaImk8MROcneGEzTtwI3hs8PkFFS9kMysz/JMX7S',0),
(4,4,'13800000004','海底捞店长','$2a$10$mjQjKGXz7mSxMjaImk8MROcneGEzTtwI3hs8PkFFS9kMysz/JMX7S',0),
(5,5,'13800000005','铜锅涮肉店长','$2a$10$mjQjKGXz7mSxMjaImk8MROcneGEzTtwI3hs8PkFFS9kMysz/JMX7S',0),
(6,6,'13800000006','炭火烤肉店长','$2a$10$mjQjKGXz7mSxMjaImk8MROcneGEzTtwI3hs8PkFFS9kMysz/JMX7S',0),
(7,7,'13800000007','深夜串场店长','$2a$10$mjQjKGXz7mSxMjaImk8MROcneGEzTtwI3hs8PkFFS9kMysz/JMX7S',0),
(8,8,'13800000008','烤肉研究所店长','$2a$10$mjQjKGXz7mSxMjaImk8MROcneGEzTtwI3hs8PkFFS9kMysz/JMX7S',0),
(9,9,'13800000009','木屋烧烤店长','$2a$10$mjQjKGXz7mSxMjaImk8MROcneGEzTtwI3hs8PkFFS9kMysz/JMX7S',0),
(10,10,'13800000010','拾光咖啡店长','$2a$10$mjQjKGXz7mSxMjaImk8MROcneGEzTtwI3hs8PkFFS9kMysz/JMX7S',0),
(11,11,'13800000011','漫咖啡店长','$2a$10$mjQjKGXz7mSxMjaImk8MROcneGEzTtwI3hs8PkFFS9kMysz/JMX7S',0),
(12,12,'13800000012','小蓝瓶店长','$2a$10$mjQjKGXz7mSxMjaImk8MROcneGEzTtwI3hs8PkFFS9kMysz/JMX7S',0),
(13,13,'13800000013','胡同咖啡店长','$2a$10$mjQjKGXz7mSxMjaImk8MROcneGEzTtwI3hs8PkFFS9kMysz/JMX7S',0),
(14,14,'13800000014','猫爪咖啡店长','$2a$10$mjQjKGXz7mSxMjaImk8MROcneGEzTtwI3hs8PkFFS9kMysz/JMX7S',0),
(15,15,'13800000015','江南小厨店长','$2a$10$mjQjKGXz7mSxMjaImk8MROcneGEzTtwI3hs8PkFFS9kMysz/JMX7S',0),
(16,16,'13800000016','外婆家店长','$2a$10$mjQjKGXz7mSxMjaImk8MROcneGEzTtwI3hs8PkFFS9kMysz/JMX7S',0),
(17,17,'13800000017','弄堂里店长','$2a$10$mjQjKGXz7mSxMjaImk8MROcneGEzTtwI3hs8PkFFS9kMysz/JMX7S',0),
(18,18,'13800000018','苏浙汇店长','$2a$10$mjQjKGXz7mSxMjaImk8MROcneGEzTtwI3hs8PkFFS9kMysz/JMX7S',0),
(19,19,'13800000019','鮨心屋店长','$2a$10$mjQjKGXz7mSxMjaImk8MROcneGEzTtwI3hs8PkFFS9kMysz/JMX7S',0),
(20,20,'13800000020','一风堂店长','$2a$10$mjQjKGXz7mSxMjaImk8MROcneGEzTtwI3hs8PkFFS9kMysz/JMX7S',0),
(21,21,'13800000021','炉端烧店长','$2a$10$mjQjKGXz7mSxMjaImk8MROcneGEzTtwI3hs8PkFFS9kMysz/JMX7S',0),
(22,22,'13800000022','元气寿司店长','$2a$10$mjQjKGXz7mSxMjaImk8MROcneGEzTtwI3hs8PkFFS9kMysz/JMX7S',0),
(23,23,'13800000023','蓝蛙店长','$2a$10$mjQjKGXz7mSxMjaImk8MROcneGEzTtwI3hs8PkFFS9kMysz/JMX7S',0),
(24,24,'13800000024','牛排家店长','$2a$10$mjQjKGXz7mSxMjaImk8MROcneGEzTtwI3hs8PkFFS9kMysz/JMX7S',0),
(25,25,'13800000025','意面工坊店长','$2a$10$mjQjKGXz7mSxMjaImk8MROcneGEzTtwI3hs8PkFFS9kMysz/JMX7S',0),
(26,26,'13800000026','满记甜品店长','$2a$10$mjQjKGXz7mSxMjaImk8MROcneGEzTtwI3hs8PkFFS9kMysz/JMX7S',0),
(27,27,'13800000027','好利来店长','$2a$10$mjQjKGXz7mSxMjaImk8MROcneGEzTtwI3hs8PkFFS9kMysz/JMX7S',0),
(28,28,'13800000028','芋圆物语店长','$2a$10$mjQjKGXz7mSxMjaImk8MROcneGEzTtwI3hs8PkFFS9kMysz/JMX7S',0),
(29,29,'13800000029','亲子餐厅店长','$2a$10$mjQjKGXz7mSxMjaImk8MROcneGEzTtwI3hs8PkFFS9kMysz/JMX7S',0),
(30,30,'13800000030','宝贝厨房店长','$2a$10$mjQjKGXz7mSxMjaImk8MROcneGEzTtwI3hs8PkFFS9kMysz/JMX7S',0)
ON DUPLICATE KEY UPDATE
  merchant_id = VALUES(merchant_id),
  name = VALUES(name),
  password_hash = VALUES(password_hash),
  status = VALUES(status);

-- 30 个已下架菜品样例（status=0，id 101-130）：merchant 1-30 各一条，C 端列表不查询 status=0。
-- 同 id 已存在时 IGNORE，不覆盖人工改过的数据。
INSERT IGNORE INTO product (id,merchant_id,title,description,original_price,sale_price,stock,sold_count,status) VALUES
(101,1,'野生菌锅底','牛肝菌 + 松茸 + 鸡枞菌 + 老母鸡汤底，秋冬限定',128.00,98.00,40,18,0),
(102,2,'现炸小酥肉','现点现炸，花椒香酥，配干碟',42.00,28.00,80,36,0),
(103,3,'手打牛肉丸（生）','当天现打牛腿肉丸，涮 3 分钟弹牙',58.00,42.00,60,22,0),
(104,4,'捞派手工捞面','现场表演拉面，一根面下锅',22.00,15.00,120,48,0),
(105,5,'手切鲜羊上脑','锡盟羔羊上脑，清水锅最佳',138.00,108.00,30,8,0),
(106,6,'炭烤战斧羊排','整块羊排炭火慢烤，配孜然辣椒面',188.00,148.00,25,16,0),
(107,7,'锡纸烤脑花','麻辣脑花配折耳根，夜市限定',38.00,26.00,70,42,0),
(108,8,'和牛肋条','澳洲和牛肋条，炭火七分熟',168.00,128.00,35,24,0),
(109,9,'蒜蓉烤生蚝 6 只','湛江生蚝 + 蒜蓉粉丝，现开现烤',78.00,58.00,50,33,0),
(110,10,'桂花拿铁','当季干桂花 + 浓缩咖啡 + 燕麦奶',42.00,34.00,90,28,0),
(111,11,'耶加雪菲手冲','柑橘与茉莉花香，浅烘单品豆',58.00,45.00,60,19,0),
(112,12,'冷萃气泡美式','12 小时冷萃 + 苏打水，清爽解腻',46.00,36.00,80,31,0),
(113,13,'山楂气泡冷萃','露台特调，山楂果酱 + 冷萃 + 气泡水',52.00,42.00,60,15,0),
(114,14,'猫爪拉花拿铁','猫爪拉花 + 猫爪棉花糖，拍照限定',48.00,38.00,70,27,0),
(115,15,'腌笃鲜','春笋 + 咸肉 + 鲜五花，慢炖 3 小时',128.00,98.00,40,12,0),
(116,16,'杭帮茶香鸡','龙井茶熏童子鸡，外皮酥香',98.00,78.00,50,21,0),
(117,17,'蟹粉豆腐','现拆蟹粉 + 嫩豆腐，拌饭一绝',168.00,128.00,30,9,0),
(118,18,'清蒸鲥鱼','带鳞清蒸，酒酿火腿提鲜',388.00,328.00,20,5,0),
(119,19,'北海道海胆刺身','当季马粪海胆 2 瓣 + 紫苏叶',168.00,138.00,20,7,0),
(120,20,'明太子煎饺','博多风味一口煎饺 6 只，配明太子酱',38.00,28.00,90,34,0),
(121,21,'炭烤金吉鱼','北海道金吉鱼整条炭烤，配萝卜泥',288.00,238.00,15,4,0),
(122,22,'三文鱼亲子卷','三文鱼 + 鱼籽 + 牛油果，4 贯',68.00,48.00,70,26,0),
(123,23,'黑松露蘑菇汤','口蘑 + 黑松露酱 + 奶油，配蒜香面包',48.00,36.00,60,23,0),
(124,24,'惠灵顿牛排','菲力 + 蘑菇酱 + 酥皮，需等 30 分钟',588.00,488.00,10,3,0),
(125,25,'玛格丽特披萨','现揉面团 + 水牛芝士 + 罗勒叶',98.00,78.00,50,29,0),
(126,26,'芒果班戟','当季芒果 + 动物奶油，2 个装',32.00,22.00,80,39,0),
(127,27,'芋泥麻薯盒子','荔浦芋泥 + 拉丝麻薯 + 肉松',36.00,26.00,60,17,0),
(128,28,'烧仙草奶茶','仙草冻 + 红豆 + 珍珠 + 鲜奶',26.00,18.00,100,44,0),
(129,29,'儿童乐园 2 小时畅玩券','沙池 + 滑梯 + 积木区，1 小 1 大陪同',98.00,68.00,50,30,0),
(130,30,'儿童烘焙体验课','3-5 岁亲子课，做曲奇 6 块 + 打包盒',168.00,128.00,30,11,0);

-- 6 个在售套餐改成售罄样例：只改 stock，可重复执行；id 不存在时是空操作。
UPDATE product SET stock = 0 WHERE id IN (13,33,45,63,88,99);
