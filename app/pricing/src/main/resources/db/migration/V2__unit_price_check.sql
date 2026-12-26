-- amount e currency continuam texto: numeric sem escala mudaria 12.50 para 12.5,
-- e o mapper do DE-5 faz BigDecimal desse texto. O CHECK só recusa o que não
-- é um decimal ou uma moeda de 3 letras.
ALTER TABLE unit_price ADD CONSTRAINT ck_unit_price_amount
    CHECK (amount ~ '^-?[0-9]+([.][0-9]+)?$');
ALTER TABLE unit_price ADD CONSTRAINT ck_unit_price_currency
    CHECK (currency ~ '^[A-Z]{3}$');
