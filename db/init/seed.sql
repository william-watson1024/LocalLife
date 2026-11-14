SET NAMES utf8mb4;
USE locallife;

INSERT INTO merchant (id,name,category,address,avg_price,rating,has_private_room,metro_distance_m,spicy_level,status) VALUES
(1,'Shu Jiu Xiang Hotpot','hotpot','Jianguo Rd 88',128.00,4.7,1,200,3,1),
(2,'Jiang Nan Kitchen','jiangzhe','Shuangjing Bridge East',88.00,4.5,0,500,0,1),
(3,'Shi Guang Coffee','coffee','Dawang Rd SOHO',35.00,4.6,0,150,0,1),
(4,'Charcoal BBQ','bbq','Sanlitun South',150.00,4.4,1,800,1,1);

INSERT INTO product (id,merchant_id,title,description,original_price,sale_price,stock,sold_count,status) VALUES
(1,1,'Hotpot set for two','beef + veg + drinks',256.00,168.00,100,0,1),
(2,1,'Hotpot set for four','double soup + beef',488.00,328.00,50,0,1),
(3,2,'Home style set for two','fish + shrimp + rice',196.00,138.00,100,0,1),
(4,2,'Business lunch','one meat one veg',58.00,39.00,200,0,1),
(5,3,'Pour over coffee','single origin',48.00,32.00,300,0,1),
(6,3,'Afternoon tea for two','latte x2 + cake',136.00,88.00,150,0,1),
(7,4,'BBQ set for two','beef + pork + wings',298.00,198.00,80,0,1),
(8,4,'BBQ all you can eat','platter x4',598.00,398.00,30,0,1);

INSERT INTO coupon_template (id,merchant_id,title,threshold_amount,discount_amount,total_count,issued_count,per_user_limit,valid_days,status) VALUES
(1,NULL,'New user 20 off 100',100.00,20.00,10000,0,1,7,1),
(2,1,'Hotpot 50 off 200',200.00,50.00,1000,0,1,7,1),
(3,3,'Coffee 10 off 30',30.00,10.00,2000,0,1,7,1);