# One VPC over two availability zones, without a NAT gateway (ADR 0022). The load balancer, the tasks and the ops
# instance are in public subnets with public addresses, to reach ECR, Docker Hub and CloudWatch. Kafka, Redis and
# PostgreSQL are in private subnets, which have no route out. The security groups below admit only the traffic
# each rule names.

data "aws_availability_zones" "available" {
  state = "available"
}

locals {
  azs = slice(data.aws_availability_zones.available.names, 0, 2)
}

resource "aws_vpc" "main" {
  cidr_block           = "10.40.0.0/16"
  enable_dns_support   = true
  enable_dns_hostnames = true

  tags = { Name = "trucketa" }
}

resource "aws_internet_gateway" "main" {
  vpc_id = aws_vpc.main.id
}

resource "aws_subnet" "public" {
  count = 2

  vpc_id                  = aws_vpc.main.id
  availability_zone       = local.azs[count.index]
  cidr_block              = cidrsubnet(aws_vpc.main.cidr_block, 8, count.index)
  map_public_ip_on_launch = true

  tags = { Name = "trucketa-public-${local.azs[count.index]}" }
}

resource "aws_subnet" "private" {
  count = 2

  vpc_id            = aws_vpc.main.id
  availability_zone = local.azs[count.index]
  cidr_block        = cidrsubnet(aws_vpc.main.cidr_block, 8, 10 + count.index)

  tags = { Name = "trucketa-private-${local.azs[count.index]}" }
}

resource "aws_route_table" "public" {
  vpc_id = aws_vpc.main.id

  route {
    cidr_block = "0.0.0.0/0"
    gateway_id = aws_internet_gateway.main.id
  }
}

resource "aws_route_table_association" "public" {
  count = 2

  subnet_id      = aws_subnet.public[count.index].id
  route_table_id = aws_route_table.public.id
}

resource "aws_security_group" "alb" {
  name_prefix = "trucketa-alb-"
  description = "The load balancer"
  vpc_id      = aws_vpc.main.id
}

resource "aws_security_group" "services" {
  name_prefix = "trucketa-services-"
  description = "The services, Schema Registry and the one-off tasks"
  vpc_id      = aws_vpc.main.id
}

resource "aws_security_group" "ops" {
  name_prefix = "trucketa-ops-"
  description = "The ops instance"
  vpc_id      = aws_vpc.main.id
}

resource "aws_security_group" "kafka" {
  name_prefix = "trucketa-kafka-"
  description = "The MSK brokers"
  vpc_id      = aws_vpc.main.id
}

resource "aws_security_group" "redis" {
  name_prefix = "trucketa-redis-"
  description = "ElastiCache"
  vpc_id      = aws_vpc.main.id
}

resource "aws_security_group" "postgres" {
  name_prefix = "trucketa-postgres-"
  description = "RDS PostgreSQL"
  vpc_id      = aws_vpc.main.id
}

locals {
  # The load balancer's listeners: the map (tracking-api), Grafana on the ops instance, and the ingest API.
  listener_ports = { map = 80, grafana = 3000, ingest = 8085 }
}

resource "aws_vpc_security_group_ingress_rule" "alb_from_allowed" {
  for_each = {
    for pair in setproduct(var.allowed_cidrs, values(local.listener_ports)) : "${pair[0]} ${pair[1]}" => pair
  }

  security_group_id = aws_security_group.alb.id
  cidr_ipv4         = each.value[0]
  from_port         = each.value[1]
  to_port           = each.value[1]
  ip_protocol       = "tcp"
}

# The load test, on the ops instance, reaches the ingest API through the load balancer, which sees the instance's
# public address.
resource "aws_vpc_security_group_ingress_rule" "alb_from_ops" {
  security_group_id = aws_security_group.alb.id
  cidr_ipv4         = "${aws_instance.ops.public_ip}/32"
  from_port         = local.listener_ports.ingest
  to_port           = local.listener_ports.ingest
  ip_protocol       = "tcp"
}

resource "aws_vpc_security_group_egress_rule" "alb" {
  security_group_id = aws_security_group.alb.id
  cidr_ipv4         = aws_vpc.main.cidr_block
  ip_protocol       = "-1"
}

resource "aws_vpc_security_group_ingress_rule" "services_from_alb" {
  for_each = toset(["8085", "8087"])

  security_group_id            = aws_security_group.services.id
  referenced_security_group_id = aws_security_group.alb.id
  from_port                    = tonumber(each.key)
  to_port                      = tonumber(each.key)
  ip_protocol                  = "tcp"
}

# Between tasks: Schema Registry, and the simulator to the ingest API.
resource "aws_vpc_security_group_ingress_rule" "services_from_services" {
  security_group_id            = aws_security_group.services.id
  referenced_security_group_id = aws_security_group.services.id
  ip_protocol                  = "-1"
}

# Prometheus' scrapes (8085 to 8089), and Schema Registry (8081) for checks by hand.
resource "aws_vpc_security_group_ingress_rule" "services_from_ops" {
  security_group_id            = aws_security_group.services.id
  referenced_security_group_id = aws_security_group.ops.id
  from_port                    = 8081
  to_port                      = 8089
  ip_protocol                  = "tcp"
}

resource "aws_vpc_security_group_egress_rule" "services" {
  security_group_id = aws_security_group.services.id
  cidr_ipv4         = "0.0.0.0/0"
  ip_protocol       = "-1"
}

# Traces from the services' agents to Tempo.
resource "aws_vpc_security_group_ingress_rule" "ops_from_services" {
  security_group_id            = aws_security_group.ops.id
  referenced_security_group_id = aws_security_group.services.id
  from_port                    = 4318
  to_port                      = 4318
  ip_protocol                  = "tcp"
}

resource "aws_vpc_security_group_ingress_rule" "ops_from_alb" {
  security_group_id            = aws_security_group.ops.id
  referenced_security_group_id = aws_security_group.alb.id
  from_port                    = local.listener_ports.grafana
  to_port                      = local.listener_ports.grafana
  ip_protocol                  = "tcp"
}

resource "aws_vpc_security_group_egress_rule" "ops" {
  security_group_id = aws_security_group.ops.id
  cidr_ipv4         = "0.0.0.0/0"
  ip_protocol       = "-1"
}

locals {
  # Kafka over TLS, Redis and PostgreSQL, each reached by the services and the ops instance only.
  data_stores = {
    kafka    = { group = aws_security_group.kafka.id, port = 9094 }
    redis    = { group = aws_security_group.redis.id, port = 6379 }
    postgres = { group = aws_security_group.postgres.id, port = 5432 }
  }
  data_store_clients = {
    services = aws_security_group.services.id
    ops      = aws_security_group.ops.id
  }
}

resource "aws_vpc_security_group_ingress_rule" "data_stores" {
  for_each = {
    for pair in setproduct(keys(local.data_stores), keys(local.data_store_clients)) :
    "${pair[0]} from ${pair[1]}" => { store = local.data_stores[pair[0]], client = local.data_store_clients[pair[1]] }
  }

  security_group_id            = each.value.store.group
  referenced_security_group_id = each.value.client
  from_port                    = each.value.store.port
  to_port                      = each.value.store.port
  ip_protocol                  = "tcp"
}

# Traffic among the brokers, as a VPC's default security group allows within itself.
resource "aws_vpc_security_group_ingress_rule" "kafka_self" {
  security_group_id            = aws_security_group.kafka.id
  referenced_security_group_id = aws_security_group.kafka.id
  ip_protocol                  = "-1"
}

resource "aws_vpc_security_group_egress_rule" "kafka_self" {
  security_group_id            = aws_security_group.kafka.id
  referenced_security_group_id = aws_security_group.kafka.id
  ip_protocol                  = "-1"
}
