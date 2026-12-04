FROM python:3.12-slim
WORKDIR /app
COPY requirements.txt .
RUN pip install --no-cache-dir -r requirements.txt
COPY ssbn ./ssbn
RUN useradd --system ssbn
USER ssbn
EXPOSE 8000
CMD ["uvicorn", "ssbn.main:app", "--host", "0.0.0.0", "--port", "8000"]
