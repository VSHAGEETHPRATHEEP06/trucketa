# Redis for the live map, and PostgreSQL with PostGIS for the history (ADR 0022).

resource "aws_elasticache_subnet_group" "redis" {
  name       = "trucketa"
  subnet_ids = aws_subnet.private[*].id
}

# One node, with cluster mode disabled: tracking-api's progress script uses the keys of many routes in one call
# (ADR 0021). TLS in transit; the services turn it on with SPRING_DATA_REDIS_SSL_ENABLED.
resource "aws_elasticache_replication_group" "redis" {
  replication_group_id       = "trucketa"
  description                = "TruckETA live map: latest progress per route, and updates by pub/sub"
  engine                     = "redis"
  engine_version             = "7.1"
  parameter_group_name       = "default.redis7"
  node_type                  = var.redis_node_type
  num_cache_clusters         = 1
  port                       = 6379
  subnet_group_name          = aws_elasticache_subnet_group.redis.name
  security_group_ids         = [aws_security_group.redis.id]
  at_rest_encryption_enabled = true
  transit_encryption_enabled = true
  apply_immediately          = true
}

resource "aws_db_subnet_group" "postgres" {
  name       = "trucketa"
  subnet_ids = aws_subnet.private[*].id
}

# PostgreSQL 17 as locally; the history's first migration creates the PostGIS extension, which RDS offers. RDS keeps
# the password in Secrets Manager, and ECS hands it to the tasks: it is neither in the code nor in Terraform's state.
# No backups and no final snapshot: the history of a demo is not kept.
resource "aws_db_instance" "postgres" {
  identifier                  = "trucketa"
  engine                      = "postgres"
  engine_version              = "17"
  instance_class              = var.postgres_instance_class
  allocated_storage           = 20
  storage_type                = "gp3"
  db_name                     = "trucketa"
  username                    = "trucketa"
  manage_master_user_password = true
  db_subnet_group_name        = aws_db_subnet_group.postgres.name
  vpc_security_group_ids      = [aws_security_group.postgres.id]
  publicly_accessible         = false
  backup_retention_period     = 0
  skip_final_snapshot         = true
  apply_immediately           = true
}
