# TruckETA in AWS for a demo or a load test, destroyed after it (ADR 0022). Apply ../base first: the budget alarm and
# the image repositories.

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
