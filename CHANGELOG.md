# Changelog

## 0.1.1

- `scripts/cleanup.sh` stopped before it had removed anything if one of the images of others was not there. That is
  usual after `make up`, because a build does not keep the images that it starts from. The pipeline runs it now.

## 0.1.0

The first version: campaigns and budgets, the auction, the ad server on its own event loop, events exactly once into
ClickHouse, reports, the click model in C++, and visitors that check the whole network.
