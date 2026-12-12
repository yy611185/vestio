import re
from datetime import date
from decimal import Decimal
from typing import Annotated, Literal

from pydantic import BaseModel, BeforeValidator, ConfigDict, Field, WithJsonSchema, field_validator, model_validator


def exact(value):
    if not isinstance(value, str) or not re.fullmatch(r"-?[0-9]{1,30}(?:\.[0-9]{1,24})?", value):
        raise ValueError("须为十进制字符串，最多 30 位整数和 24 位小数")
    return Decimal(value)


Exact = Annotated[Decimal, BeforeValidator(exact), WithJsonSchema({"type": "string"})]
Name = Annotated[str, Field(min_length=1, max_length=120)]
Username = Annotated[str, Field(min_length=1, max_length=100)]


class Input(BaseModel):
    model_config = ConfigDict(extra="forbid", str_strip_whitespace=True)

    @field_validator("*", mode="before")
    @classmethod
    def clean_input(cls, value):
        if isinstance(value, str) and re.search(r"[\x00-\x08\x0b\x0c\x0e-\x1f\ufffe\uffff]", value):
            raise ValueError("请移除无效控制字符")
        return value


class Credentials(Input):
    username: Username
    password: Annotated[str, Field(min_length=8, max_length=128)]


class NewPassword(Input):
    new_password: Annotated[str, Field(min_length=8, max_length=128)]

    @field_validator("new_password")
    @classmethod
    def strong(cls, value):
        return validate_password(value)


def validate_password(value):
    if not re.search(r"[a-z]", value) or not re.search(r"[0-9]", value):
        raise ValueError("密码至少 8 位，需包含小写字母和数字")
    return value


class Register(Credentials):
    invite: Name

    @field_validator("password")
    @classmethod
    def strong(cls, value):
        return validate_password(value)


class PasswordChange(NewPassword):
    current_password: Annotated[str, Field(min_length=8, max_length=128)]


class InviteCode(Input):
    invite: Name


class NameInput(Input):
    name: Name


class AccountInput(NameInput):
    platform: Name


HK_MARKETS = {"HK", "HKEX", "SEHK", "XHKG"}


def hk_identity(market, code):
    match = re.fullmatch(r"([0-9]{1,5})(?:[.]HK)?", code)
    if market not in HK_MARKETS or not match or not int(match[1]):
        raise ValueError("港股使用 HK 市场和 1 至 5 位数字代码，例如 00700 或 0700.HK")
    return "HK", match[1].zfill(5)


class ProductInput(NameInput):
    kind: Literal["us_stock", "hk_stock", "fund", "qdii", "money"]
    market: Annotated[str, Field(min_length=1, max_length=24, pattern=r"^[A-Z0-9._-]+$")]
    code: Annotated[str, Field(min_length=1, max_length=40, pattern=r"^[A-Z0-9._-]+$")]
    currency: Literal["USD", "HKD", "CNY"]

    @field_validator("kind", mode="before")
    @classmethod
    def legacy_stock(cls, value):
        return "us_stock" if value == "stock" else value

    @field_validator("market", "code", mode="before")
    @classmethod
    def normalize_symbol(cls, value):
        return value.strip().upper() if isinstance(value, str) else value

    @model_validator(mode="after")
    def identity(self):
        if self.kind == "hk_stock":
            self.market, self.code = hk_identity(self.market, self.code)
            if self.currency != "HKD":
                raise ValueError("港股原币须为 HKD")
        elif self.kind == "us_stock":
            if self.market in {"FUND", "FX"} | HK_MARKETS or self.code.endswith(".HK") or self.currency != "USD":
                raise ValueError("美股需指定证券市场及 USD")
        elif self.market != "FUND" or self.currency != "CNY" or not re.fullmatch(r"[0-9]{6}", self.code):
            raise ValueError("基金使用 FUND 市场、六位份额类别代码及 CNY")
        return self


class TradeInput(Input):
    account_id: int = Field(gt=0)
    product_id: int = Field(gt=0)
    date: date

    @field_validator("date", mode="before")
    @classmethod
    def iso_date(cls, value):
        if not isinstance(value, str) or not re.fullmatch(r"[0-9]{4}-[0-9]{2}-[0-9]{2}", value):
            raise ValueError("请使用 YYYY-MM-DD 日期")
        return value

    kind: Literal["opening", "buy", "sell", "dividend", "reinvest", "split", "money_update"]
    quantity: Exact | None = None
    price: Exact | None = None
    amount: Exact | None = None
    fee: Exact = Decimal(0)
    ratio: Exact | None = None
    balance: Exact | None = None
    income: Exact | None = None
    income_mode: Literal["incremental", "cumulative"] | None = None
    note: str = Field("", max_length=500)

    @model_validator(mode="after")
    def fields_for_kind(self):
        required, optional = {
            "opening": ({"quantity"}, {"price", "amount", "fee"}),
            "buy": ({"quantity", "price"}, {"fee"}),
            "sell": ({"quantity", "price"}, {"fee"}),
            "dividend": ({"amount"}, {"fee"}),
            "reinvest": ({"amount", "quantity"}, {"fee"}),
            "split": ({"ratio"}, set()),
            "money_update": ({"balance", "income", "income_mode"}, set()),
        }[self.kind]
        values = self.model_dump(exclude_none=True)
        fields = set(values) - {"kind", "date", "account_id", "product_id", "note"}
        if self.fee == 0:
            fields.discard("fee")
        if not required <= fields <= required | optional:
            raise ValueError("交易类型与提供字段不匹配")
        if self.kind == "opening" and len(fields & {"price", "amount"}) != 1:
            raise ValueError("期初持仓须填写总成本或均价")
        field_names = {
            "quantity": "份额",
            "ratio": "拆股倍数",
            "price": "成交单价",
            "amount": "金额",
            "fee": "费用",
            "balance": "平台余额",
        }
        for field in ("quantity", "ratio", "price"):
            if field in fields and values[field] <= 0:
                raise ValueError(f"{field_names[field]}须大于零")
        for field in ("amount", "fee", "balance"):
            if field in fields and values[field] < 0:
                raise ValueError(f"{field_names[field]}须大于等于零")
        if self.kind in {"dividend", "reinvest"} and self.fee > self.amount:
            raise ValueError("税费不能超过分红")
        return self


def validated_trade(data, product):
    from .calc import today

    if data.date.year < 1900:
        raise ValueError("业务日期不能早于 1900 年")
    if data.date > today():
        raise ValueError("业务日期不能在未来")
    if (product.kind == "money") != (data.kind == "money_update") or (
        data.kind == "split" and product.kind not in {"us_stock", "hk_stock"}
    ):
        raise ValueError("此标的不支持该交易类型")
    return dict(**data.model_dump(), currency=product.currency)
