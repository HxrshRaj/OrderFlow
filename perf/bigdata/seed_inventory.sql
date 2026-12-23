-- psql -v products=100000 : adds synthetic catalogue items BIG-0000001 ...
\set ON_ERROR_STOP on
SELECT setseed(0.42);
INSERT INTO inventory_item (sku, name, available_quantity)
SELECT 'BIG-' || lpad(g::text, 7, '0'),
       (ARRAY['Compact','Wireless','Ergonomic','Portable','Premium','Foldable','Magnetic','Adjustable','Slim','Rugged',
              'Silent','Smart','Classic','Ultra','Eco','Heavy-Duty','Mini','Modular','Backlit','Universal'])[1 + g % 20] || ' ' ||
       (ARRAY['Aluminium','Bamboo','Carbon','Leather','Steel','Walnut','Glass','Canvas','Rubber','Ceramic',
              'Titanium','Oak','Felt','Mesh','Silicone','Copper','Nylon'])[1 + (g / 20) % 17] || ' ' ||
       (ARRAY['Mouse','Keyboard','Monitor','Headset','Webcam','Desk Lamp','Laptop Stand','USB Hub','Charger','Cable',
              'Backpack','Notebook','Speaker','Microphone','Office Chair','Footrest','Tablet','Printer','Router','Power Bank',
              'Desk Mat','Whiteboard','Projector','Docking Station','Earbuds','Phone Case','Screen Protector','Stylus','Tripod'])[1 + (g / 340) % 29] || ' ' ||
       chr(65 + g % 26) || (100 + g % 899),
       (random() * 100000)::int + 1000
  FROM generate_series(1, :products) g
ON CONFLICT (sku) DO NOTHING;
VACUUM ANALYZE inventory_item;
SELECT count(*) AS products, pg_size_pretty(pg_database_size(current_database())) AS database_size FROM inventory_item;
