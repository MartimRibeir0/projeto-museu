# Accuracy report: Model S and Model T on Tiny ImageNet

This document describes every experiment of the image-classification part of the project, the metrics
obtained (accuracy, precision, recall, F1, confusion matrices), the charts, and an analysis of the results.

Reproduce everything with:

```bash
python experiments.py      # trains and evaluates the 12 experiments (~2 h on an RTX 3060 Laptop GPU)
python report.py           # regenerates the tables and the figures in report/figures/
```

The tables and figures in the **Results** section are produced by `report.py` from
`runs/experiments/*/results.json`. The text in the other sections was written by hand from these numbers.

## 1. Problem and dataset

- **Task:** single-label classification into **200 classes** (animals, objects, vehicles, food, places…),
  the same labels the museum backend suggests for uploaded photographs.
- **Dataset:** [Tiny ImageNet](https://www.kaggle.com/datasets/akash2sharma/tiny-imagenet), a 200-class
  subset of ImageNet at **64×64 px, RGB (3 channels)**. It has 500 labelled training images per class and
  50 labelled validation images per class. Its own test split has no labels, so it is not used.
- **Splits** (fixed seed, stratified per class, so all three are balanced):
  - **train:** 90,000 images (450/class) from the Tiny ImageNet *train* folder
  - **validation:** 10,000 images (50/class), also held out from *train*, used only to pick the best epoch
  - **test:** 10,000 images (50/class), the official Tiny ImageNet *val* folder, used once per experiment

  All three are far above the 2000 / 1000 / 1000 minimum.
- **Preprocessing:** pixels scaled to [0, 1] and normalized with the ImageNet mean/std. Model T works at
  128×128 (bilinear upscaling of the 64 px images), the resolution where its pretrained filters work well.

## 2. Models

### Model S: designed from scratch (`ModelS` in `experiments.py`, 5.05 M parameters)

```
input 3×64×64
[Conv3×3(64)  → BN → ReLU] ×2 → MaxPool   → 64×32×32
[Conv3×3(128) → BN → ReLU] ×2 → MaxPool   → 128×16×16
[Conv3×3(256) → BN → ReLU] ×2 → MaxPool   → 256×8×8
[Conv3×3(512) → BN → ReLU] ×2 → MaxPool   → 512×4×4
GlobalAvgPool → Dropout(p) → Linear(512→512) → ReLU → Dropout(p) → Linear(512→200)
```

It is a VGG-style network adapted to small images. It has 3×3 convolutions only, doubles the channels
whenever the resolution halves, and uses batch normalization for stable training at a high learning rate.
Global average pooling replaces large fully-connected layers, which keeps the parameter count low.
Weights use Kaiming initialization.

### Model T: transfer learning (ResNet-18 pretrained on ImageNet-1k, 11.28 M parameters)

The torchvision ResNet-18 (`IMAGENET1K_V1` weights), with its 1000-class head replaced by a new
`Linear(512→200)` layer. Two ways of using it:

- **Feature extraction (T1, T2):** the whole convolutional backbone is frozen, BatchNorm statistics
  included. Only the new head (0.10 M parameters) is trained.
- **Fine-tuning (T3, T4):** all layers are trained. The pretrained backbone uses a learning rate 10× smaller
  than the new head, so the pretrained features are adjusted gently rather than overwritten.

> Note: ImageNet-1k contains the 200 Tiny ImageNet classes (with other images, at higher resolution).
> The pretrained features are therefore very well suited to this task. This is the setting where transfer
> learning helps most, and the gap between Model S and Model T should be read with that in mind.

## 3. Training protocol (common to all experiments)

| Setting | Model S | Model T |
|---|---|---|
| Epochs | 20 | 6 |
| Batch size | 256 | 128 |
| Learning-rate schedule | 1 epoch linear warm-up, then cosine decay to 0 | same |
| Peak learning rate | SGD 0.1 / AdamW 0.002 | AdamW 0.001 (head), 0.0001 (backbone) |
| Weight decay (when on) | SGD 5e-4 / AdamW 0.05 (decoupled) | 0.05 |
| Mixed precision | bfloat16 autocast, gradient clipping at norm 5 | same |
| Model selection | epoch with the best **validation** accuracy; that checkpoint is evaluated on **test** | same |
| Seed | 42 (same data order and initialization for every experiment) | same |

**Losses**
- *Cross-entropy* (CE): the standard loss for multi-class classification.
- *Focal loss* (γ = 2): FL = −(1 − p_true)^γ · log p_true. It down-weights examples the model already
  classifies confidently and focuses training on the hard ones.

**Optimizers**
- *SGD* with Nesterov momentum 0.9.
- *AdamW*: Adam with decoupled weight decay.

**Regularization techniques**
- *Weight decay* (L2 penalty on the weights; not applied to biases and BatchNorm parameters).
- *Dropout* (p = 0.3) before each of the two linear layers of the classifier.
- *Label smoothing* (0.1): the target is 0.9 for the true class and 0.1 spread over the others (S8).
- *Data augmentation* also acts as a regularizer. It is studied separately below.

**Data augmentation** (done on the GPU, a different random draw for every image at every epoch):
- random resized crop (35–100 % of the area, aspect ratio 3/4–4/3)
- horizontal flip (p = 0.5)
- colour jitter: brightness, contrast and saturation ±30 %, applied to 80 % of the images

**Metrics:** accuracy and top-5 accuracy, plus per-class precision, recall and F1, averaged over the 200
classes (macro average). The report also gives the full 200×200 confusion matrix, a zoom on the most
confused classes, and per-class F1 values.

## 4. Experiments

Each comparison changes **one factor** against a reference run:

| Factor studied | Experiments |
|---|---|
| Loss function | S1 (cross-entropy) vs S3 (focal) |
| Optimizer | S1 (SGD) vs S2 (AdamW) |
| Regularization | S4 (none), S5 (weight decay), S6 (dropout), S1 (weight decay + dropout), S8 (+ label smoothing) |
| Data augmentation, Model S | S1 (without) vs S7 (with) |
| Transfer learning mode | T1/T2 (feature extraction) vs T3/T4 (fine-tuning) |
| Data augmentation, Model T | T1 vs T2, T3 vs T4 |

## 5. Results

<!-- RESULTS:START (generated by report.py, do not edit by hand) -->

### Data splits

| Split | Images | Per class | Source |
|---|---:|---:|---|
| Train | 90,000 | 450 | Tiny ImageNet *train*, minus the validation hold-out |
| Validation | 10,000 | 50 | held out from Tiny ImageNet *train* (model selection) |
| Test | 10,000 | 50 | official Tiny ImageNet *val* (used once per experiment) |

All images are RGB (3 channels), 64×64 px, 200 classes.

### Configuration of every experiment

| Exp. | Model | Loss | Optimizer (lr) | Weight decay | Dropout | Label smooth. | Augment. | Trainable / total params | Epochs |
|---|---|---|---|---:|---:|---:|---|---:|---:|
| S1_baseline | S (scratch) | cross-entropy | SGD+Nesterov (0.1) | 0.0005 | 0.3 | 0.0 | no | 5.05M / 5.05M | 20 |
| S2_adamw | S (scratch) | cross-entropy | AdamW (0.002) | 0.05 | 0.3 | 0.0 | no | 5.05M / 5.05M | 20 |
| S3_focal | S (scratch) | focal (γ=2) | SGD+Nesterov (0.1) | 0.0005 | 0.3 | 0.0 | no | 5.05M / 5.05M | 20 |
| S4_noreg | S (scratch) | cross-entropy | SGD+Nesterov (0.1) | 0 | 0.0 | 0.0 | no | 5.05M / 5.05M | 20 |
| S5_wd_only | S (scratch) | cross-entropy | SGD+Nesterov (0.1) | 0.0005 | 0.0 | 0.0 | no | 5.05M / 5.05M | 20 |
| S6_dropout_only | S (scratch) | cross-entropy | SGD+Nesterov (0.1) | 0 | 0.3 | 0.0 | no | 5.05M / 5.05M | 20 |
| S7_aug | S (scratch) | cross-entropy | SGD+Nesterov (0.1) | 0.0005 | 0.3 | 0.0 | yes | 5.05M / 5.05M | 20 |
| S8_aug_ls | S (scratch) | cross-entropy | SGD+Nesterov (0.1) | 0.0005 | 0.3 | 0.1 | yes | 5.05M / 5.05M | 20 |
| T1_fe | T, feature extraction | cross-entropy | AdamW (0.001) | 0.05 | – | 0 | no | 0.10M / 11.28M | 6 |
| T2_fe_aug | T, feature extraction | cross-entropy | AdamW (0.001) | 0.05 | – | 0 | yes | 0.10M / 11.28M | 6 |
| T3_ft | T, fine-tuning | cross-entropy | AdamW (0.001) | 0.05 | – | 0 | no | 11.28M / 11.28M | 6 |
| T4_ft_aug | T, fine-tuning | cross-entropy | AdamW (0.001) | 0.05 | – | 0 | yes | 11.28M / 11.28M | 6 |

### Test-set results

Metrics of the checkpoint with the best validation accuracy, on the 10,000 test images. Precision, recall and F1 are macro-averaged over the 200 classes (the test set is balanced, so weighted averages are practically identical).

| Exp. | Accuracy % | Top-5 % | Precision % | Recall % | F1 % | Best val acc % | Best epoch | Train acc at best % | Train–val gap (pp) | Train time (min) |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| S1_baseline | 48.06 | 74.30 | 49.14 | 48.06 | 48.31 | 47.26 | 20 | 91.07 | 43.8 | 12.8 |
| S2_adamw | 47.34 | 73.65 | 47.83 | 47.34 | 47.08 | 46.42 | 16 | 80.00 | 33.6 | 12.8 |
| S3_focal | 47.26 | 74.13 | 48.32 | 47.26 | 47.48 | 46.13 | 19 | 87.78 | 41.7 | 12.3 |
| S4_noreg | 47.83 | 73.95 | 48.83 | 47.83 | 48.05 | 47.05 | 17 | 99.90 | 52.9 | 12.4 |
| S5_wd_only | 49.68 | 75.36 | 50.41 | 49.68 | 49.78 | 49.09 | 19 | 99.96 | 50.9 | 12.5 |
| S6_dropout_only | 45.66 | 72.54 | 46.13 | 45.66 | 45.65 | 45.98 | 20 | 84.31 | 38.3 | 12.7 |
| S7_aug | 42.58 | 70.09 | 49.35 | 42.58 | 42.54 | 41.87 | 19 | 49.92 | 8.0 | 13.2 |
| S8_aug_ls | 41.88 | 70.00 | 48.58 | 41.88 | 41.82 | 41.35 | 19 | 49.80 | 8.4 | 13.1 |
| T1_fe | 60.59 | 83.17 | 60.83 | 60.59 | 60.42 | 60.15 | 6 | 68.72 | 8.6 | 1.4 |
| T2_fe_aug | 60.92 | 83.01 | 61.33 | 60.92 | 60.73 | 60.13 | 6 | 59.68 | -0.5 | 1.7 |
| T3_ft | 68.61 | 88.85 | 68.98 | 68.61 | 68.60 | 68.38 | 6 | 99.94 | 31.6 | 3.9 |
| **T4_ft_aug** | **70.36** | 89.63 | 70.71 | 70.36 | 70.26 | 69.66 | 6 | 77.07 | 7.4 | 4.1 |

![Test metrics](report/figures/test_metrics.png)

### Effect of each factor

Differences in test accuracy and macro F1 (percentage points), changing one factor at a time. The last column is the train–validation accuracy gap before → after.

| Factor | Runs | Δ accuracy (pp) | Δ F1 (pp) | Gap (pp) |
|---|---|---:|---:|---|
| Loss: focal vs cross-entropy | S1 → S3 | -0.80 | -0.83 | 43.8 → 41.7 |
| Optimizer: AdamW vs SGD | S1 → S2 | -0.72 | -1.23 | 43.8 → 33.6 |
| Weight decay alone vs none | S4 → S5 | +1.85 | +1.72 | 52.9 → 50.9 |
| Dropout alone vs none | S4 → S6 | -2.17 | -2.41 | 52.9 → 38.3 |
| Weight decay + dropout vs none | S4 → S1 | +0.23 | +0.26 | 52.9 → 43.8 |
| Data augmentation (Model S) | S1 → S7 | -5.48 | -5.77 | 43.8 → 8.0 |
| Label smoothing on top of augmentation | S7 → S8 | -0.70 | -0.72 | 8.0 → 8.4 |
| Data augmentation (T, feature extraction) | T1 → T2 | +0.33 | +0.31 | 8.6 → -0.5 |
| Data augmentation (T, fine-tuning) | T3 → T4 | +1.75 | +1.66 | 31.6 → 7.4 |
| Fine-tuning vs feature extraction (no aug) | T1 → T3 | +8.02 | +8.18 | 8.6 → 31.6 |
| Fine-tuning vs feature extraction (aug) | T2 → T4 | +9.44 | +9.53 | -0.5 → 7.4 |

![Generalization gap](report/figures/generalization_gap.png)

#### Loss function (Model S)

![Loss function (Model S)](report/figures/compare_loss_function.png)

#### Optimizer (Model S)

![Optimizer (Model S)](report/figures/compare_optimizer.png)

#### Regularization (Model S)

![Regularization (Model S)](report/figures/compare_regularization.png)

#### Data augmentation (Model S)

![Data augmentation (Model S)](report/figures/compare_data_augmentation.png)

#### Transfer learning (Model T)

![Transfer learning (Model T)](report/figures/compare_transfer_learning.png)

### Confusion matrices

Row-normalized (each row sums to 1) on a log colour scale so that small confusions stay visible; a perfect model is a dark diagonal.

![All confusion matrices](report/figures/confusion_all.png)

#### S1_baseline

![Confusion matrix S1_baseline](report/figures/confusion_S1_baseline.png)

![Most confused classes S1_baseline](report/figures/confusion_zoom_S1_baseline.png)

Most frequent mistakes (out of 50 test images per class):

| True class | Predicted as | Count | % of the class |
|---|---|---:|---:|
| convertible | sports car | 13 | 26% |
| beach wagon | convertible | 13 | 26% |
| sports car | convertible | 12 | 24% |
| convertible | beach wagon | 12 | 24% |
| beer bottle | pop bottle | 11 | 22% |
| snail | slug | 11 | 22% |
| grasshopper | mantis | 10 | 20% |
| moving van | police van | 9 | 18% |
| American lobster | ice cream | 9 | 18% |
| basketball | volleyball | 9 | 18% |

![Per-class F1 S1_baseline](report/figures/per_class_f1_S1_baseline.png)

#### S5_wd_only

![Confusion matrix S5_wd_only](report/figures/confusion_S5_wd_only.png)

![Most confused classes S5_wd_only](report/figures/confusion_zoom_S5_wd_only.png)

Most frequent mistakes (out of 50 test images per class):

| True class | Predicted as | Count | % of the class |
|---|---|---:|---:|
| beer bottle | pop bottle | 13 | 26% |
| frying pan | wok | 10 | 20% |
| tabby | Egyptian cat | 10 | 20% |
| sports car | convertible | 10 | 20% |
| convertible | beach wagon | 9 | 18% |
| seashore | lakeside | 9 | 18% |
| grasshopper | mantis | 8 | 16% |
| bullfrog | tailed frog | 8 | 16% |
| magnetic compass | stopwatch | 8 | 16% |
| lakeside | seashore | 8 | 16% |

![Per-class F1 S5_wd_only](report/figures/per_class_f1_S5_wd_only.png)

#### T4_ft_aug

![Confusion matrix T4_ft_aug](report/figures/confusion_T4_ft_aug.png)

![Most confused classes T4_ft_aug](report/figures/confusion_zoom_T4_ft_aug.png)

Most frequent mistakes (out of 50 test images per class):

| True class | Predicted as | Count | % of the class |
|---|---|---:|---:|
| Egyptian cat | tabby | 14 | 28% |
| frying pan | wok | 12 | 24% |
| orange | lemon | 11 | 22% |
| pop bottle | beer bottle | 11 | 22% |
| beach wagon | convertible | 10 | 20% |
| sports car | convertible | 10 | 20% |
| Labrador retriever | golden retriever | 9 | 18% |
| convertible | beach wagon | 9 | 18% |
| basketball | volleyball | 8 | 16% |
| lakeside | seashore | 7 | 14% |

![Per-class F1 T4_ft_aug](report/figures/per_class_f1_T4_ft_aug.png)

![F1 distribution](report/figures/f1_distribution.png)

### Training curves of every experiment

<details><summary>S1_baseline</summary>

![S1_baseline](report/figures/curves_S1_baseline.png)

</details>

<details><summary>S2_adamw</summary>

![S2_adamw](report/figures/curves_S2_adamw.png)

</details>

<details><summary>S3_focal</summary>

![S3_focal](report/figures/curves_S3_focal.png)

</details>

<details><summary>S4_noreg</summary>

![S4_noreg](report/figures/curves_S4_noreg.png)

</details>

<details><summary>S5_wd_only</summary>

![S5_wd_only](report/figures/curves_S5_wd_only.png)

</details>

<details><summary>S6_dropout_only</summary>

![S6_dropout_only](report/figures/curves_S6_dropout_only.png)

</details>

<details><summary>S7_aug</summary>

![S7_aug](report/figures/curves_S7_aug.png)

</details>

<details><summary>S8_aug_ls</summary>

![S8_aug_ls](report/figures/curves_S8_aug_ls.png)

</details>

<details><summary>T1_fe</summary>

![T1_fe](report/figures/curves_T1_fe.png)

</details>

<details><summary>T2_fe_aug</summary>

![T2_fe_aug](report/figures/curves_T2_fe_aug.png)

</details>

<details><summary>T3_ft</summary>

![T3_ft](report/figures/curves_T3_ft.png)

</details>

<details><summary>T4_ft_aug</summary>

![T4_ft_aug](report/figures/curves_T4_ft_aug.png)

</details>

<!-- RESULTS:END -->

## 6. Analysis

### 6.1 Overall picture

| | Best run | Test accuracy | Top-5 | Macro F1 |
|---|---|---:|---:|---:|
| Model S (from scratch) | S5_wd_only | 49.68 % | 75.36 % | 49.78 % |
| Model T (transfer learning) | T4_ft_aug | **70.36 %** | **89.63 %** | **70.26 %** |
| Random guess | – | 0.5 % | 2.5 % | – |

Both models are about 100× better than chance on a 200-class problem. The pretrained model is about
**+20 pp** better than the best model trained from scratch, and its training took 4 minutes instead of 13.
For every run, test accuracy is within about 1 pp of validation accuracy. So selecting the epoch on the
validation set did not overfit, and the test numbers are a fair estimate of performance on new images.

Precision, recall and F1 follow accuracy closely in almost all runs. Because the test set is balanced
(50 images per class), macro recall is exactly the accuracy. The exception is data augmentation on
Model S (S7, S8), where precision is about 7 pp above recall (see 6.5).

### 6.2 Loss functions (S1 vs S3)

The focal loss scored **−0.8 pp** accuracy and −0.8 pp F1 compared with cross-entropy, with an almost
identical learning curve. Focal loss is designed for strongly **imbalanced** problems such as object
detection, where most examples are easy background. Tiny ImageNet is perfectly balanced, and with 200
classes almost no example is "easy" early in training. So the extra weight on hard examples brings nothing
here, and it slightly weakens the gradient signal. A difference this small (<1 pp, a single seed) is close
to run-to-run noise. The conclusion is that **focal loss gives no benefit on a balanced dataset**, and
cross-entropy stays the default.

### 6.3 Optimizers (S1 vs S2)

AdamW reached **−0.7 pp** accuracy compared with SGD + Nesterov (47.34 % vs 48.06 %). AdamW learned
faster in the first epochs and reached its best validation accuracy at epoch 16 (SGD at epoch 20). Its
train accuracy was also much lower (80 % vs 91 %), so its train–validation gap was smaller (33.6 vs
43.8 pp). This matches the usual observation that adaptive optimizers converge faster on CNNs, while SGD
with momentum generalizes as well or slightly better at the end of a full schedule. AdamW was kept for
Model T, where its robustness to the learning rate is useful for fine-tuning.

### 6.4 Regularization (S4, S5, S6, S1, S8)

Without regularization (S4), Model S **memorizes the training set**: train accuracy reaches 99.9 % while
validation stalls at about 47 %. From epoch 9 onwards the validation loss rises steadily (2.5 → 3.5, see
the regularization chart). This is classic overfitting: the network becomes over-confident on images it
gets wrong.

- **Weight decay (S5)** gave the best Model S: **+1.85 pp** over S4 (49.68 %). Train accuracy still reaches
  ~100 %, but the validation loss stays far lower (2.78 vs 3.46). Penalising large weights keeps the
  decision function smoother, so it generalizes better even though it can still fit the training data.
- **Dropout (S6)** cut the train–validation gap the most among the explicit regularizers (52.9 → 38.3 pp).
  However, it **lowered** test accuracy by 2.2 pp: with p = 0.3 on both classifier layers and only 20
  epochs, the network underfits slightly (train accuracy 84 %).
- **Weight decay + dropout (S1)** fell between the two (+0.2 pp over no regularization), with the lowest
  validation loss of all non-augmented runs (2.58).
- **Label smoothing (S8)** added to augmentation made no measurable difference (−0.7 pp vs S7).

Conclusion: every technique reduced overfitting (smaller gap, lower validation loss). For accuracy at a
fixed 20-epoch budget, **weight decay alone was best**, and dropout needs more epochs to pay off.

### 6.5 Data augmentation on Model S (S1 vs S7)

Augmentation changed the training dynamics the most. **The train–validation gap went from 43.8 pp to
8.0 pp**: the model no longer memorizes the training images, because it never sees the same crop twice.
Within the 20-epoch budget, however, test accuracy was **5.5 pp lower** (42.58 % vs 48.06 %).

The curves explain why: S7 is **underfitting, not overfitting**. Its train accuracy (50 %) is barely above
its validation accuracy, and its validation curve was still rising when the learning-rate schedule
reached zero. Augmentation makes the training task much harder, so a network of this size needs more
epochs (typically 2–3×) to benefit from it. With 20 epochs the non-augmented model is still in the phase
where memorization has not yet hurt it badly.

S7 also shows the largest precision/recall imbalance (macro precision 49.4 % vs recall 42.6 %). A few
classes become "attractors" for uncertain predictions, for example *spider web*: recall 82 % but
precision only 11 %. Random crops of textured backgrounds look like webs, so many images of other classes
are put there. Their own precision drops, and the recall of the classes they take images from drops too.

### 6.6 Model T: feature extraction vs fine-tuning (T1–T4)

- **Feature extraction** (T1/T2: 0.1 M trainable parameters, 1.5 min) already reaches **60.6–60.9 %**,
  11 pp above the best model trained from scratch. ImageNet features separate these classes well even when
  frozen. Its gap is small (8.6 pp without augmentation), because a single linear layer cannot memorize
  90,000 images.
- **Fine-tuning** (T3/T4) adds **+8.0 pp (without augmentation) and +9.4 pp (with augmentation)** over
  feature extraction. Adjusting every layer lets the filters adapt to the low-resolution (64 px, upscaled)
  images, which differ from the 224 px images the network was pretrained on.
- **Augmentation helps Model T, unlike Model S:** +0.3 pp for feature extraction and **+1.75 pp for
  fine-tuning**. Without augmentation, fine-tuning memorizes the training set within 6 epochs (99.9 % train,
  31.6 pp gap); with augmentation the gap drops to 7.4 pp and test accuracy rises to the best result,
  70.36 %. The pretrained model already has good features, so it does not need many epochs to fit the
  augmented data. Augmentation then acts purely as regularization.

### 6.7 What the confusion matrices show

Every confusion matrix is dominated by a strong diagonal. The off-diagonal errors are not random: they
concentrate on **visually and semantically similar pairs**. For the best model (T4), the most frequent
confusions are:

- *Egyptian cat → tabby* (28 % of its test images)
- *frying pan → wok* (24 %)
- *orange → lemon* (22 %)
- *pop bottle → beer bottle* (22 %)
- the three car classes *beach wagon / convertible / sports car* (each confused with the others 10–20 %
  of the time)
- *Labrador → golden retriever* (18 %)
- *basketball → volleyball* (16 %)

These are fine-grained distinctions that are hard to make at 64×64 px, often hard even for a person.

Per-class F1 tells the same story:

- **Best classes:** objects with a distinctive shape or colour, such as *monarch butterfly*, *goldfish*,
  *dugong*, *water tower*, *bullet train* and *triumphal arch* (F1 0.90–0.95 with T4).
- **Worst classes:** thin or small objects that occupy a few pixels or appear in cluttered scenes, such as
  *plunger*, *syringe*, *wooden spoon*, *pole* and *bannister* (F1 0.38–0.46 with T4, under 0.20 with
  Model S).

The same weak classes appear in every experiment, which suggests image resolution limits them, not the
choice of model.

## 7. Conclusions

1. **Transfer learning wins clearly.** Fine-tuned ResNet-18 with augmentation (T4) reached **70.4 %**
   accuracy, 89.6 % top-5 and 0.703 macro F1, against 49.7 % for the best model trained from scratch.
   It also trained 3× faster.
2. **Fine-tuning > feature extraction** (+8–9 pp), and **augmentation helps the pretrained model**
   (+1.75 pp when fine-tuning), because it removes the overfitting that fine-tuning otherwise shows.
3. For **Model S**, the loss (CE vs focal) and the optimizer (SGD vs AdamW) changed accuracy by less than
   1 pp. Regularization changed **how** the model generalizes far more than the final accuracy:
   weight decay was the most effective technique (+1.85 pp).
4. Data augmentation almost eliminated Model S's overfitting (gap 44 → 8 pp), but within 20 epochs it left
   the model underfitting (−5.5 pp). A longer schedule would be needed to benefit from it.
5. The remaining errors are fine-grained confusions (cat breeds, cars, bottles, citrus) and thin objects,
   both limited by the 64×64 resolution.

**Limitations and next steps:**
- Every configuration was trained once (seed 42), so differences under ~1 pp should not be taken as
  significant. Repeating each run with 3 seeds would give error bars.
- Model S with augmentation should be retrained with 50–60 epochs
  (`python experiments.py --only S7 S8 --force --s-epochs 60`).
- The production service uses a much larger fine-tuned ViT-B/16 (86 M parameters, `finetune.py`). It
  reaches 91.8 % on the same 10,000 test images, which shows how far a bigger pretrained model can go. It
  was trained with a different recipe (mixup/cutmix, EMA), so it is not part of this controlled comparison.
