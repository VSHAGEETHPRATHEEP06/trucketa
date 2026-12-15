# The part of the AWS deployment that stays between demos (ADR 0022): the budget alarm, applied before anything
# else, and the image repositories. Everything that is billed by the hour is in ../stack, destroyed after each demo.

terraform {
  required_version = ">= 1.6"

  required_providers {
    aws = {
      source  = "hashicorp/aws"
      version = "~> 6.0"
    }
  }
}

provider "aws" {
  region = var.region

  default_tags {
    tags = {
      Project = "trucketa"
    }
  }
}

variable "region" {
  description = "AWS region, the same as the stack's."
  type        = string
  default     = "ap-south-1"
}

variable "alert_email" {
  description = "Where AWS Budgets sends its alerts."
  type        = string
}

variable "monthly_budget_usd" {
  description = "Alerts at 50% and 100% of this amount spent in a month, and when the month's forecast passes it."
  type        = number
  default     = 20
}

locals {
  images = ["ingest-api", "tracking-streams", "notifier", "tracking-api", "history", "travel-times", "fleet-simulator"]
}

# Counts everything the account spends, not only TruckETA's resources.
resource "aws_budgets_budget" "monthly" {
  name         = "trucketa-monthly"
  budget_type  = "COST"
  limit_amount = tostring(var.monthly_budget_usd)
  limit_unit   = "USD"
  time_unit    = "MONTHLY"

  notification {
    comparison_operator        = "GREATER_THAN"
    threshold                  = 50
    threshold_type             = "PERCENTAGE"
    notification_type          = "ACTUAL"
    subscriber_email_addresses = [var.alert_email]
  }

  notification {
    comparison_operator        = "GREATER_THAN"
    threshold                  = 100
    threshold_type             = "PERCENTAGE"
    notification_type          = "ACTUAL"
    subscriber_email_addresses = [var.alert_email]
  }

  notification {
    comparison_operator        = "GREATER_THAN"
    threshold                  = 100
    threshold_type             = "PERCENTAGE"
    notification_type          = "FORECASTED"
    subscriber_email_addresses = [var.alert_email]
  }
}

resource "aws_ecr_repository" "service" {
  for_each = toset(local.images)

  name                 = "trucketa/${each.key}"
  image_tag_mutability = "MUTABLE"
  # A destroy removes the images with the repositories.
  force_delete = true
}

resource "aws_ecr_lifecycle_policy" "service" {
  for_each = aws_ecr_repository.service

  repository = each.value.name
  policy = jsonencode({
    rules = [{
      rulePriority = 1
      description  = "Keep the five newest images"
      selection = {
        tagStatus   = "any"
        countType   = "imageCountMoreThan"
        countNumber = 5
      }
      action = { type = "expire" }
    }]
  })
}

output "region" {
  value = var.region
}

output "registry" {
  description = "The account's ECR registry, for docker login."
  value       = split("/", aws_ecr_repository.service["ingest-api"].repository_url)[0]
}
