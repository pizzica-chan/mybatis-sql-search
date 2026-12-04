package com.example.probe;

/** XML で Bean にし、property 要素で InkPrinter を入れる */
public class PrintJob {

    private Printer device;

    public void setPrinter(Printer printer) {
        this.device = printer;
    }

    public void run() {
        device.print();
    }
}
