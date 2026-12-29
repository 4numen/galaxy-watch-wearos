// SPDX-License-Identifier: GPL-2.0
/*
 * SM-R800 Bluetooth power and low-power wake pins for the BCM43012 on uart5.
 *
 *   gpios[0] = BT_EN     (gpg5-1, chip power/reset)
 *   gpios[1] = BT_WAKE   (gpg2-1, AP -> chip, active high)
 *   gpios[2] = HOST_WAKE (gpa1-2, chip -> AP, active high)
 *
 * While low-power mode is off, BT_WAKE stays high and the chip never sleeps.
 * The Broadcom Android library turns LPM on through /proc/bluetooth/sleep:
 *   lpm     write 1/0
 *   btwrite write 1 before host UART traffic
 *   btwake / hostwake  read the current pin levels
 * BT_WAKE then drops after BT_IDLE_MS with no btwrite. HOST_WAKE is a wakeup
 * IRQ so the chip can resume the AP. UART resume still has to clear the
 * latched MODEM interrupt; that fix stays in the serial driver.
 */
#include <linux/delay.h>
#include <linux/gpio.h>
#include <linux/interrupt.h>
#include <linux/module.h>
#include <linux/of.h>
#include <linux/of_gpio.h>
#include <linux/platform_device.h>
#include <linux/proc_fs.h>
#include <linux/rfkill.h>
#include <linux/seq_file.h>
#include <linux/timer.h>
#include <linux/uaccess.h>
#include <linux/pm_wakeup.h>

#define BT_IDLE_MS 5000

struct r800_bt {
	int en, wake, host_wake, host_irq;
	bool powered;
	bool lpm;
	bool wake_high;
	bool host_awake;
	struct rfkill *rfk;
	struct timer_list idle_timer;
	struct wakeup_source *ws;
	struct proc_dir_entry *proc_dir;
	spinlock_t lock;
};

static struct r800_bt *r800_bt_dev;

static void r800_bt_set_wake_locked(struct r800_bt *bt, bool high)
{
	gpio_set_value(bt->wake, high ? 1 : 0);
	bt->wake_high = high;
}

static void r800_bt_idle(struct timer_list *t)
{
	struct r800_bt *bt = from_timer(bt, t, idle_timer);
	unsigned long flags;

	spin_lock_irqsave(&bt->lock, flags);
	if (bt->powered && bt->lpm && !bt->host_awake)
		r800_bt_set_wake_locked(bt, false);
	spin_unlock_irqrestore(&bt->lock, flags);
}

static void r800_bt_kick_locked(struct r800_bt *bt)
{
	if (!bt->powered)
		return;
	r800_bt_set_wake_locked(bt, true);
	if (bt->lpm)
		mod_timer(&bt->idle_timer, jiffies + msecs_to_jiffies(BT_IDLE_MS));
}

static irqreturn_t r800_bt_hostwake_isr(int irq, void *data)
{
	struct r800_bt *bt = data;
	unsigned long flags;
	int level = gpio_get_value(bt->host_wake);

	spin_lock_irqsave(&bt->lock, flags);
	if (level) {
		bt->host_awake = true;
		r800_bt_kick_locked(bt);
		__pm_stay_awake(bt->ws);
	} else {
		bt->host_awake = false;
		__pm_wakeup_event(bt->ws, 500);
		if (bt->powered && bt->lpm)
			mod_timer(&bt->idle_timer,
				  jiffies + msecs_to_jiffies(BT_IDLE_MS));
	}
	spin_unlock_irqrestore(&bt->lock, flags);
	return IRQ_HANDLED;
}

static int r800_bt_set_block(void *data, bool blocked)
{
	struct r800_bt *bt = data;
	unsigned long flags;

	pr_info("r800-bt: power %s\n", blocked ? "off" : "on");
	spin_lock_irqsave(&bt->lock, flags);
	if (blocked) {
		bt->powered = false;
		bt->lpm = false;
		bt->host_awake = false;
		del_timer(&bt->idle_timer);
		r800_bt_set_wake_locked(bt, false);
		gpio_set_value(bt->en, 0);
		__pm_relax(bt->ws);
	} else {
		spin_unlock_irqrestore(&bt->lock, flags);
		gpio_set_value(bt->en, 0);
		msleep(20);
		gpio_set_value(bt->en, 1);
		msleep(100);	/* BCM43012 needs ~50 ms after reset before HCI */
		spin_lock_irqsave(&bt->lock, flags);
		bt->powered = true;
		bt->lpm = false;
		r800_bt_set_wake_locked(bt, true);
	}
	spin_unlock_irqrestore(&bt->lock, flags);

	if (blocked && bt->host_irq > 0)
		disable_irq_wake(bt->host_irq);
	else if (!blocked && bt->host_irq > 0 && enable_irq_wake(bt->host_irq))
		pr_warn("r800-bt: HOST_WAKE cannot wake the AP from suspend\n");
	return 0;
}

static const struct rfkill_ops r800_bt_ops = {
	.set_block = r800_bt_set_block,
};

static int r800_bt_proc_show(struct seq_file *m, void *v)
{
	struct r800_bt *bt = r800_bt_dev;
	const char *name = m->private;

	if (!bt)
		return 0;
	if (!strcmp(name, "lpm"))
		seq_printf(m, "%d\n", bt->lpm ? 1 : 0);
	else if (!strcmp(name, "btwake"))
		seq_printf(m, "%d\n", gpio_get_value(bt->wake));
	else if (!strcmp(name, "hostwake"))
		seq_printf(m, "%d\n", gpio_get_value(bt->host_wake));
	else
		seq_puts(m, "0\n");
	return 0;
}

static int r800_bt_proc_open(struct inode *inode, struct file *file)
{
	return single_open(file, r800_bt_proc_show, PDE_DATA(inode));
}

static ssize_t r800_bt_proc_write(struct file *file, const char __user *buf,
				  size_t count, loff_t *ppos)
{
	struct r800_bt *bt = r800_bt_dev;
	const char *name = PDE_DATA(file_inode(file));
	char c = '0';
	unsigned long flags;

	if (!bt || !count)
		return -ENODEV;
	if (get_user(c, buf))
		return -EFAULT;

	spin_lock_irqsave(&bt->lock, flags);
	if (!strcmp(name, "lpm")) {
		bt->lpm = c != '0';
		if (!bt->lpm) {
			del_timer(&bt->idle_timer);
			if (bt->powered)
				r800_bt_set_wake_locked(bt, true);
		} else {
			r800_bt_kick_locked(bt);
		}
		pr_info("r800-bt: lpm %s\n", bt->lpm ? "on" : "off");
	} else if (!strcmp(name, "btwrite") && c != '0') {
		r800_bt_kick_locked(bt);
	}
	spin_unlock_irqrestore(&bt->lock, flags);
	return count;
}

static const struct file_operations r800_bt_proc_fops = {
	.owner = THIS_MODULE,
	.open = r800_bt_proc_open,
	.read = seq_read,
	.write = r800_bt_proc_write,
	.llseek = seq_lseek,
	.release = single_release,
};

static void r800_bt_proc_init(struct r800_bt *bt)
{
	proc_mkdir("bluetooth", NULL);
	bt->proc_dir = proc_mkdir("bluetooth/sleep", NULL);
	if (!bt->proc_dir)
		return;
	proc_create_data("lpm", 0666, bt->proc_dir, &r800_bt_proc_fops, "lpm");
	proc_create_data("btwrite", 0666, bt->proc_dir, &r800_bt_proc_fops, "btwrite");
	proc_create_data("btwake", 0444, bt->proc_dir, &r800_bt_proc_fops, "btwake");
	proc_create_data("hostwake", 0444, bt->proc_dir, &r800_bt_proc_fops, "hostwake");
}

static int r800_bt_probe(struct platform_device *pdev)
{
	struct device_node *np = pdev->dev.of_node;
	struct r800_bt *bt;
	int ret;

	bt = devm_kzalloc(&pdev->dev, sizeof(*bt), GFP_KERNEL);
	if (!bt)
		return -ENOMEM;
	spin_lock_init(&bt->lock);
	bt->en = of_get_gpio(np, 0);
	bt->wake = of_get_gpio(np, 1);
	bt->host_wake = of_get_gpio(np, 2);
	if (!gpio_is_valid(bt->en) || !gpio_is_valid(bt->wake) ||
	    !gpio_is_valid(bt->host_wake)) {
		dev_err(&pdev->dev, "bad gpios %d %d %d\n",
			bt->en, bt->wake, bt->host_wake);
		return -EINVAL;
	}
	ret = devm_gpio_request_one(&pdev->dev, bt->en, GPIOF_OUT_INIT_LOW, "bt_en");
	if (!ret)
		ret = devm_gpio_request_one(&pdev->dev, bt->wake, GPIOF_OUT_INIT_LOW, "bt_wake");
	if (!ret)
		ret = devm_gpio_request_one(&pdev->dev, bt->host_wake, GPIOF_IN, "bt_host_wake");
	if (ret) {
		dev_err(&pdev->dev, "gpio request failed: %d\n", ret);
		return ret;
	}

	bt->host_irq = gpio_to_irq(bt->host_wake);
	if (bt->host_irq < 0) {
		dev_err(&pdev->dev, "HOST_WAKE irq failed: %d\n", bt->host_irq);
		return bt->host_irq;
	}
	ret = devm_request_irq(&pdev->dev, bt->host_irq, r800_bt_hostwake_isr,
			       IRQF_TRIGGER_RISING | IRQF_TRIGGER_FALLING,
			       "bt_host_wake", bt);
	if (ret) {
		dev_err(&pdev->dev, "HOST_WAKE irq request failed: %d\n", ret);
		return ret;
	}

	bt->ws = wakeup_source_register(&pdev->dev, "r800-bt");
	timer_setup(&bt->idle_timer, r800_bt_idle, 0);

	bt->rfk = rfkill_alloc("bcm43012", &pdev->dev, RFKILL_TYPE_BLUETOOTH,
			       &r800_bt_ops, bt);
	if (!bt->rfk)
		return -ENOMEM;
	rfkill_init_sw_state(bt->rfk, true);	/* start powered off */
	ret = rfkill_register(bt->rfk);
	if (ret) {
		rfkill_destroy(bt->rfk);
		return ret;
	}
	r800_bt_dev = bt;
	r800_bt_proc_init(bt);
	platform_set_drvdata(pdev, bt);
	dev_info(&pdev->dev, "BCM43012 rfkill ready (en %d, wake %d, host_wake %d irq %d)\n",
		 bt->en, bt->wake, bt->host_wake, bt->host_irq);
	return 0;
}

static int r800_bt_remove(struct platform_device *pdev)
{
	struct r800_bt *bt = platform_get_drvdata(pdev);

	del_timer_sync(&bt->idle_timer);
	remove_proc_subtree("bluetooth/sleep", NULL);
	rfkill_unregister(bt->rfk);
	rfkill_destroy(bt->rfk);
	wakeup_source_unregister(bt->ws);
	r800_bt_dev = NULL;
	return 0;
}

static const struct of_device_id r800_bt_of_match[] = {
	{ .compatible = "samsung,bcm43xx" },
	{ }
};

static struct platform_driver r800_bt_driver = {
	.probe = r800_bt_probe,
	.remove = r800_bt_remove,
	.driver = {
		.name = "r800-bt-power",
		.of_match_table = r800_bt_of_match,
	},
};
module_platform_driver(r800_bt_driver);
MODULE_LICENSE("GPL");
