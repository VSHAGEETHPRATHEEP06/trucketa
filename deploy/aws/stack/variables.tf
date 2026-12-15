variable "region" {
  description = "AWS region, the same as ../base's. Mumbai is the closest to the simulated depot in Colombo."
  type        = string
  default     = "ap-south-1"
}

variable "allowed_cidrs" {
  description = "Addresses that may open the map, Grafana and the ingest API, e.g. [\"203.0.113.7/32\"] for your own."
  type        = list(string)
}

variable "image_tag" {
  description = "Tag of the service images in ECR. push-images.sh writes it to image.auto.tfvars."
  type        = string
}

variable "kafka_version" {
  description = "MSK's name for the Kafka version; `aws kafka list-kafka-versions` lists the names in the region."
  type        = string
  default     = "4.1.x.kraft"
}

variable "kafka_broker_type" {
  description = "Size of the two MSK brokers, one in each availability zone."
  type        = string
  default     = "kafka.m7g.large"
}

variable "redis_node_type" {
  type    = string
  default = "cache.t4g.small"
}

variable "postgres_instance_class" {
  type    = string
  default = "db.t4g.medium"
}

variable "ops_instance_type" {
  description = "The ops instance: Prometheus, Tempo, Grafana and the Gatling load test."
  type        = string
  default     = "m7g.xlarge"
}

variable "tasks" {
  description = "Tasks per service, and each task's CPU (1024 is one vCPU) and memory in MiB, as Fargate allows them."
  type = map(object({
    count  = number
    cpu    = number
    memory = number
  }))
  default = {
    "ingest-api"       = { count = 2, cpu = 1024, memory = 2048 }
    "tracking-streams" = { count = 2, cpu = 2048, memory = 4096 }
    "notifier"         = { count = 2, cpu = 1024, memory = 2048 }
    "tracking-api"     = { count = 1, cpu = 1024, memory = 2048 }
    "history"          = { count = 1, cpu = 1024, memory = 2048 }
  }
}

variable "simulator_trucks" {
  description = "Trucks the fleet simulator drives, for a demo of the map; 0 runs no simulator."
  type        = number
  default     = 0
}

variable "repo_url" {
  description = "The repository the ops instance clones, for its settings and the load test."
  type        = string
  default     = "https://github.com/VSHAGEETHPRATHEEP06/trucketa.git"
}

variable "repo_ref" {
  description = "The branch or tag the ops instance checks out."
  type        = string
  default     = "main"
}
