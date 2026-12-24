# Your semantic cache has a false-hit problem

Two people ask a language model the same thing in different words. A semantic cache notices and pays for one
answer. The recipe fits in three lines: embed the prompt, find the nearest one you have stored, and reuse
its answer if the similarity is above a threshold.

Here are two pairs of prompts, scored by bge-small-en-v1.5.

- "What causes jet lag?" and "Why do people get jet lag?" score 0.927. One answer does for both.
- "Monthly payment on a 300000 mortgage at 6 percent over 30 years?" and the same question over 15 years
  score 0.967. The first is 1,799 dollars a month and the second is 2,532.

The pair that needs two answers is the closer one. Two other models put the pairs in the same order. Any
threshold low enough to reuse the first answer also reuses the second, and the person who asked about 15
years is told 1,799 dollars. Nothing fails, and the logs show a hit.

## Reading the text

Some of these are easy to catch once you look at the words. The two mortgage questions differ by a number.
Others differ by a name, a unit, a date, or `enable` against `disable`. A few rules find that in
microseconds and with no model, and can only refuse: they never make the cache serve something it would not
have served.

I wrote eleven of them for [Kmemo](https://github.com/NaCode-Studios/Kmemo), a semantic cache for Kotlin, and
two sets of test pairs to see how well they worked. They stopped about 70% of the near misses and kept 88%
of the real rewordings.

## Then I measured it on somebody else's questions

I had written the pairs and the rules. So I took 5,296 pairs from Quora, labelled by Quora. The rules still
stopped 65% of the near misses, but they kept 79% of the rewordings, so one good answer in five was thrown
away. On PAWS, a set built to defeat anything that compares words, they stopped 14%.

Then I gave the threshold the same chance. If you tune one on those Quora pairs until it keeps as many
rewordings as the rules do, it stops more near misses than they do. On my own pairs it is the other way
round, by up to five times.

Last, I replayed two public logs of ten thousand prompts each, in order. On search engine queries, a
threshold of 0.90 served a wrong answer 47% of the time it served one. On prompts written to chat models the
same 0.90 was about as good as a setting gets. The rules did no better than a slightly higher threshold on
either.

## What I take from it

There is no threshold to recommend, and no set of rules either. The right setting depends on the embedding
model and on what people ask, and the same number is fine for one log and terrible for another.

You can find yours in an afternoon. Take two or three hundred prompts from your log, each beside the nearest
earlier one, and mark whether one answer would do for both. Choose the setting on half of them and count
the wrong answers on the other half. I tried this on both logs with 300 labels at a time. The upper bound it
gave held on the traffic that came after, in 40 draws out of 40.

If you do one thing before you turn a semantic cache on, do that. The number you get is the share of reused
answers that will be wrong, and you want to know it before your users find out.

Kmemo has a [command that does it on your log](../../README.md#try-it-on-your-own-log), without an API key
and without serving anything. The [measurements](../MEASUREMENTS.md) are published with the commands that
produce them.
