CREATE TABLE emission_factor (
  id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
  fuel_type VARCHAR(80) NOT NULL UNIQUE,
  kg_co2_per_liter DECIMAL(12,6) NOT NULL,
  source_name VARCHAR(255) NOT NULL,
  source_url VARCHAR(1000) NOT NULL,
  methodology VARCHAR(1000) NOT NULL,
  reference_year INT NOT NULL,
  active BOOLEAN NOT NULL DEFAULT TRUE,
  updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  CONSTRAINT chk_emission_factor_positive CHECK (kg_co2_per_liter > 0)
);

INSERT INTO emission_factor(fuel_type,kg_co2_per_liter,source_name,source_url,methodology,reference_year) VALUES
('Diesel',2.63,'Inventário Nacional de Emissões Atmosféricas por Veículos Automotores Rodoviários 2025','https://www.gov.br/transportes/pt-br/assuntos/sustentabilidade/mudanca-do-clima/0_ineavar_2025.pdf','CO2 de escapamento por litro; valor 2004–2024 da Tabela 4.1.1.1.c. Não inclui emissões a montante do combustível.',2024),
('Gasolina',2.23,'Inventário Nacional de Emissões Atmosféricas por Veículos Automotores Rodoviários 2025','https://www.gov.br/transportes/pt-br/assuntos/sustentabilidade/mudanca-do-clima/0_ineavar_2025.pdf','CO2 de escapamento por litro; valor 2004–2024 da Tabela 4.1.1.1.c. Não inclui emissões a montante do combustível.',2024),
('Biodiesel',2.46,'Inventário Nacional de Emissões Atmosféricas por Veículos Automotores Rodoviários 2025','https://www.gov.br/transportes/pt-br/assuntos/sustentabilidade/mudanca-do-clima/0_ineavar_2025.pdf','Fator publicado para biodiesel na Tabela 4.1.1.1.c; CO2 de escapamento. Aplicação a misturas requer composição conhecida.',2024);
