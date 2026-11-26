terraform {
  required_version = ">= 1.6"
  required_providers {
    aws = {
      source  = "hashicorp/aws"
      version = "~> 5.0"
    }
  }
  # Configure a remote state backend (S3 + lock) before first apply.
}

provider "aws" {
  region = var.region # ap-south-1 (Mumbai), per project rule

  default_tags {
    tags = { project = "album", env = var.env }
  }
}

# Originals, proxies, audio. Private; all access via presigned/CloudFront URLs.
resource "aws_s3_bucket" "media" {
  bucket = "${var.name_prefix}-${var.env}-media"
}

resource "aws_s3_bucket_public_access_block" "media" {
  bucket                  = aws_s3_bucket.media.id
  block_public_acls       = true
  block_public_policy     = true
  ignore_public_acls      = true
  restrict_public_buckets = true
}

resource "aws_s3_bucket_server_side_encryption_configuration" "media" {
  bucket = aws_s3_bucket.media.id
  rule {
    apply_server_side_encryption_by_default {
      sse_algorithm = "AES256"
    }
  }
}

resource "aws_s3_bucket_versioning" "media" {
  bucket = aws_s3_bucket.media.id
  versioning_configuration {
    status = "Enabled"
  }
}

# Job queue with a dead-letter queue (design rule 5).
resource "aws_sqs_queue" "jobs_dlq" {
  name                      = "${var.name_prefix}-${var.env}-jobs-dlq"
  message_retention_seconds = 1209600
}

resource "aws_sqs_queue" "jobs" {
  name                       = "${var.name_prefix}-${var.env}-jobs"
  visibility_timeout_seconds = 300
  redrive_policy = jsonencode({
    deadLetterTargetArn = aws_sqs_queue.jobs_dlq.arn
    maxReceiveCount     = 5
  })
}

resource "aws_cloudwatch_metric_alarm" "dlq_not_empty" {
  alarm_name          = "${var.name_prefix}-${var.env}-dlq-not-empty"
  namespace           = "AWS/SQS"
  metric_name         = "ApproximateNumberOfMessagesVisible"
  dimensions          = { QueueName = aws_sqs_queue.jobs_dlq.name }
  statistic           = "Maximum"
  period              = 300
  evaluation_periods  = 1
  threshold           = 0
  comparison_operator = "GreaterThanThreshold"
}

# TODO (next steps, intentionally not scaffolded yet): VPC, RDS Postgres, ECS Fargate service,
# CloudFront + signed URLs, ECR, Secrets Manager (APP_HMAC_SECRET), IAM roles.
