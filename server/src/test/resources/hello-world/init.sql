CREATE TABLE dim_product (
    product_id   INTEGER PRIMARY KEY,
    product_name VARCHAR(64) NOT NULL UNIQUE
);

CREATE TABLE fact_sales (
    product_id INTEGER NOT NULL REFERENCES dim_product(product_id),
    quantity   INTEGER NOT NULL,
    amount     NUMERIC(12, 2) NOT NULL
);

INSERT INTO dim_product (product_id, product_name) VALUES
    (1, 'Widget'),
    (2, 'Gadget');

INSERT INTO fact_sales (product_id, quantity, amount) VALUES
    (1, 2, 10.00),
    (1, 3, 15.00),
    (2, 4, 40.00),
    (2, 3, 20.00);
