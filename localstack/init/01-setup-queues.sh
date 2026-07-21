#!/bin/bash

echo "================================================"
echo " Financial Advisor — LocalStack init starting"
echo "================================================"

ENDPOINT="http://localhost:4566"
REGION="us-east-1"
AWS="aws --endpoint-url=$ENDPOINT --region=$REGION"

echo ""
echo "Waiting for LocalStack to be ready..."

until curl -s "$ENDPOINT/_localstack/health" | grep -q '"sqs"'; do
  printf "."
  sleep 2
done
echo " Ready."

# ── SQS Queues ───────────────────────────────────────────────────────

echo "Creating SQS queues..."

# DLQs first
$AWS sqs create-queue \
  --queue-name categorization-queue-dlq.fifo \
  --attributes FifoQueue=true,ContentBasedDeduplication=false \
  --output text --query 'QueueUrl'

$AWS sqs create-queue \
  --queue-name budget-events-queue-dlq.fifo \
  --attributes FifoQueue=true,ContentBasedDeduplication=false \
  --output text --query 'QueueUrl'

$AWS sqs create-queue \
  --queue-name budget-breach-queue-dlq.fifo \
  --attributes FifoQueue=true,ContentBasedDeduplication=false \
  --output text --query 'QueueUrl'

# Main queues second
$AWS sqs create-queue \
  --queue-name categorization-queue.fifo \
  --attributes FifoQueue=true,ContentBasedDeduplication=false,ReceiveMessageWaitTimeSeconds=10,VisibilityTimeout=60 \
  --output text --query 'QueueUrl'

$AWS sqs create-queue \
  --queue-name budget-events-queue.fifo \
  --attributes FifoQueue=true,ContentBasedDeduplication=false,VisibilityTimeout=30 \
  --output text --query 'QueueUrl'

$AWS sqs create-queue \
  --queue-name budget-breach-queue.fifo \
  --attributes FifoQueue=true,ContentBasedDeduplication=false,VisibilityTimeout=30 \
  --output text --query 'QueueUrl'

$AWS sqs create-queue \
  --queue-name insight-touch-queue \
  --attributes VisibilityTimeout=30 \
  --output text --query 'QueueUrl'

echo "All queues created."

# ── Wire DLQs ────────────────────────────────────────────────────────

echo "Wiring DLQs..."

CAT_DLQ_ARN=$($AWS sqs get-queue-attributes \
  --queue-url "$ENDPOINT/000000000000/categorization-queue-dlq.fifo" \
  --attribute-names QueueArn \
  --query 'Attributes.QueueArn' --output text)

$AWS sqs set-queue-attributes \
  --queue-url "$ENDPOINT/000000000000/categorization-queue.fifo" \
  --attributes "{\"RedrivePolicy\":\"{\\\"deadLetterTargetArn\\\":\\\"$CAT_DLQ_ARN\\\",\\\"maxReceiveCount\\\":\\\"3\\\"}\"}"

BUDGET_DLQ_ARN=$($AWS sqs get-queue-attributes \
  --queue-url "$ENDPOINT/000000000000/budget-events-queue-dlq.fifo" \
  --attribute-names QueueArn \
  --query 'Attributes.QueueArn' --output text)

$AWS sqs set-queue-attributes \
  --queue-url "$ENDPOINT/000000000000/budget-events-queue.fifo" \
  --attributes "{\"RedrivePolicy\":\"{\\\"deadLetterTargetArn\\\":\\\"$BUDGET_DLQ_ARN\\\",\\\"maxReceiveCount\\\":\\\"3\\\"}\"}"

BREACH_DLQ_ARN=$($AWS sqs get-queue-attributes \
  --queue-url "$ENDPOINT/000000000000/budget-breach-queue-dlq.fifo" \
  --attribute-names QueueArn \
  --query 'Attributes.QueueArn' --output text)

$AWS sqs set-queue-attributes \
  --queue-url "$ENDPOINT/000000000000/budget-breach-queue.fifo" \
  --attributes "{\"RedrivePolicy\":\"{\\\"deadLetterTargetArn\\\":\\\"$BREACH_DLQ_ARN\\\",\\\"maxReceiveCount\\\":\\\"3\\\"}\"}"

INSIGHT_TOUCH_DLQ_ARN=$($AWS sqs get-queue-attributes \
  --queue-url "$ENDPOINT/000000000000/insight-touch-dlq" \
  --attribute-names QueueArn \
  --query 'Attributes.QueueArn' --output text)

$AWS sqs set-queue-attributes \
  --queue-url "$ENDPOINT/000000000000/insight-touch-queue" \
  --attributes "{\"RedrivePolicy\":\"{\\\"deadLetterTargetArn\\\":\\\"$INSIGHT_TOUCH_DLQ_ARN\\\",\\\"maxReceiveCount\\\":\\\"5\\\"}\"}"

echo "DLQs wired."

# ── SNS Topic ────────────────────────────────────────────────────────

echo "Creating SNS topic..."

TOPIC_ARN=$($AWS sns create-topic \
  --name budget-alerts-topic \
  --query 'TopicArn' --output text)

echo "SNS topic created: $TOPIC_ARN"

# ── SNS Subscriptions with filter policies ───────────────────────────

echo "Creating SNS subscriptions..."

# EMAIL subscriber
# Filter: notificationTypes array contains "EMAIL"
# Matches when alert-service publishes with notificationTypes=["EMAIL"] or ["EMAIL","SMS"]
# HTTP subscription — LocalStack can deliver to HTTP endpoints locally -subscribe to email notifications for testing
$AWS sns subscribe \
  --topic-arn "$TOPIC_ARN" \
  --protocol http \
  --notification-endpoint "http://fa-mailhog:1025" \
  --attributes '{"FilterPolicy":"{\"notificationTypes\":[\"EMAIL\"]}","FilterPolicyScope":"MessageAttributes"}'


# Create a test queue
aws --endpoint-url=http://localhost:4566 sqs create-queue \
  --queue-name sns-test-queue \
  --region us-east-1

# SMS subscriber
# Filter: notificationTypes array contains "SMS"
# Subscribe it to SNS topic - subscribe to SMS notifications for testing
aws --endpoint-url=http://localhost:4566 sns subscribe \
  --topic-arn "arn:aws:sns:us-east-1:000000000000:budget-alerts-topic" \
  --protocol sqs \
  --notification-endpoint "arn:aws:sqs:us-east-1:000000000000:sns-test-queue" \
  --attributes '{"FilterPolicy":"{\"notificationTypes\":[\"SMS\"]}","FilterPolicyScope":"MessageAttributes"}' \
  --region us-east-1

echo "SNS subscriptions created."

# ── Summary ──────────────────────────────────────────────────────────

echo ""
echo "SQS queues:"
$AWS sqs list-queues --query 'QueueUrls[]' --output table

echo ""
echo "SNS topics:"
$AWS sns list-topics --query 'Topics[].TopicArn' --output table

echo ""
echo "SNS subscriptions:"
$AWS sns list-subscriptions-by-topic \
  --topic-arn "$TOPIC_ARN" \
  --query 'Subscriptions[].{Protocol:Protocol,Endpoint:Endpoint}' \
  --output table

echo ""
echo "================================================"
echo " LocalStack init complete"
echo "================================================"