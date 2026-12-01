CREATE TABLE dim_product (
    product_id INTEGER PRIMARY KEY,
    product_name VARCHAR(64) NOT NULL UNIQUE
);
CREATE TABLE fact_sales (
    row_id INTEGER PRIMARY KEY,
    product_id INTEGER NOT NULL REFERENCES dim_product(product_id),
    quantity INTEGER NOT NULL,
    amount NUMERIC(12, 2) NOT NULL
);
INSERT INTO dim_product VALUES (1, 'Widget'), (2, 'Gadget');
INSERT INTO fact_sales VALUES
    (1, 1, 2, 10.00), (2, 1, 3, 15.00),
    (3, 2, 4, 40.00), (4, 2, 3, 20.00);
