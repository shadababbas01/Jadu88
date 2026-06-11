package com.example.paymentpanel;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class SmsParser {

    public static SmsData parse(String message) {

        SmsData data = new SmsData();

        data.rawMessage = message;

        // BKASH CASH OUT
        if (message.contains("Cash Out")
                && message.contains("TrxID")) {

            data.provider = "bkash";
            data.transactionType = "deposit";

            Matcher amount =
                    Pattern.compile("Cash Out Tk\\s*([0-9,.]+)")
                            .matcher(message);

            if (amount.find()) {
                data.amount =
                        amount.group(1).replace(",", "");
            }

            Matcher sender =
                    Pattern.compile("from\\s+([0-9X*x]+)")
                            .matcher(message);

            if (sender.find()) {
                data.sender =
                        sender.group(1);
            }

            Matcher trx =
                    Pattern.compile("TrxID\\s+([A-Z0-9]+)")
                            .matcher(message);

            if (trx.find()) {
                data.trxId =
                        trx.group(1);
            }

            Matcher time =
                    Pattern.compile("at\\s+(\\d{2}/\\d{2}/\\d{4}\\s+\\d{2}:\\d{2})")
                            .matcher(message);

            if (time.find()) {
                data.receivedAt = time.group(1);
            }
        }
        // bKash CASH IN
        else if (message.contains("Cash In")
                && message.contains("TrxID")) {

            data.provider = "bkash";
            data.transactionType = "withdraw";

            Matcher amount =
                    Pattern.compile("Cash In Tk\\s*([0-9,.]+)")
                            .matcher(message);

            if (amount.find()) {
                data.amount = amount.group(1).replace(",", "");
            }

            Matcher sender =
                    Pattern.compile("to\\s+([0-9X*x]+)")
                            .matcher(message);

            if (sender.find()) {
                data.sender = sender.group(1);
            }

            Matcher trx =
                    Pattern.compile("TrxID\\s+([A-Z0-9]+)")
                            .matcher(message);

            if (trx.find()) {
                data.trxId = trx.group(1);
            }

            Matcher time =
                    Pattern.compile("at\\s+(\\d{2}/\\d{2}/\\d{4}\\s+\\d{2}:\\d{2})")
                            .matcher(message);

            if (time.find()) {
                data.receivedAt = time.group(1);
            }
        }

        // NAGAD CASH OUT
        else if (message.contains("Cash Out Received")
                && message.contains("TxnID")) {

            data.provider = "nagad";
            data.transactionType = "deposit";

            Matcher amount =
                    Pattern.compile("Amount:\\s*Tk\\s*([0-9,.]+)")
                            .matcher(message);

            if (amount.find()) {
                data.amount =
                        amount.group(1).replace(",", "");
            }

            Matcher sender =
                    Pattern.compile("Customer:\\s*([0-9*]+)")
                            .matcher(message);

            if (sender.find()) {
                data.sender =
                        sender.group(1);
            }

            Matcher trx =
                    Pattern.compile("TxnID:\\s*([A-Z0-9]+)")
                            .matcher(message);

            if (trx.find()) {
                data.trxId =
                        trx.group(1);
            }

            Matcher time =
                    Pattern.compile("(\\d{2}/\\d{2}/\\d{4}\\s+\\d{2}:\\d{2})")
                            .matcher(message);

            if (time.find()) {
                data.receivedAt = time.group(1);
            }
        }
        // NAGAD CASH IN
        else if (message.contains("Cash In Successful")
                && message.contains("TxnID")) {

            data.provider = "nagad";
            data.transactionType = "withdraw";

            Matcher amount =
                    Pattern.compile("Amount:\\s*Tk\\s*([0-9,.]+)")
                            .matcher(message);

            if (amount.find()) {
                data.amount = amount.group(1).replace(",", "");
            }

            Matcher sender =
                    Pattern.compile("Customer:\\s*([0-9*]+)")
                            .matcher(message);

            if (sender.find()) {
                data.sender = sender.group(1);
            }

            Matcher trx =
                    Pattern.compile("TxnID:\\s*([A-Z0-9]+)")
                            .matcher(message);

            if (trx.find()) {
                data.trxId = trx.group(1);
            }

            Matcher time =
                    Pattern.compile("(\\d{2}/\\d{2}/\\d{4}\\s+\\d{2}:\\d{2})")
                            .matcher(message);

            if (time.find()) {
                data.receivedAt = time.group(1);
            }
        }

        return data;
    }
}