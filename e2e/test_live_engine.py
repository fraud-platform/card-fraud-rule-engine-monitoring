"""Live checks for the MONITORING engine's public API."""

import os
from uuid import uuid4

import httpx
import pytest

from cli.test_data_setup import get_auth0_token

BASE_URL = os.environ.get("FRAUD_ENGINE_BASE_URL", "http://127.0.0.1:8081")
JWT_MODE = os.environ.get("E2E_AUTH_MODE") == "jwt"
EVALUATION_URL = "/v1/evaluate/monitoring"


@pytest.fixture(scope="module")
def authorization():
    return {"Authorization": f"Bearer {get_auth0_token()}"} if JWT_MODE else {}


@pytest.fixture
def transaction():
    return {
        "transaction_id": str(uuid4()),
        "card_hash": uuid4().hex,
        "amount": 50,
        "currency": "USD",
        "country_code": "US",
        "merchant_category_code": "5411",
        "transaction_type": "PURCHASE",
        "decision": "APPROVE",
    }


def test_engine_ready():
    response = httpx.get(f"{BASE_URL}/health/ready", timeout=10)
    assert response.status_code == 200


def test_evaluation_uses_the_running_engine(transaction, authorization):
    response = httpx.post(
        BASE_URL + EVALUATION_URL, json=transaction, headers=authorization, timeout=30
    )
    assert response.status_code == 200
    result = response.json()
    assert result["transaction_id"] == transaction["transaction_id"]
    assert result["evaluation_type"] == "MONITORING"
    assert result["decision_id"]
    assert result["decision"] == transaction["decision"]


@pytest.mark.skipif(not JWT_MODE, reason="JWT enforcement requires the authenticated test stack")
def test_evaluation_requires_authorization(transaction):
    response = httpx.post(BASE_URL + EVALUATION_URL, json=transaction, timeout=10)
    assert response.status_code in {401, 403}
